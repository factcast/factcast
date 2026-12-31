/*
 * Copyright © 2017-2026 factcast.org
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.factcast.example.petclinic.service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.factcast.core.spec.FactSpec;
import org.factcast.example.petclinic.domain.OwnerDetails;
import org.factcast.example.petclinic.domain.PetDetails;
import org.factcast.example.petclinic.events.*;
import org.factcast.example.petclinic.projections.*;
import org.factcast.example.petclinic.projections.aggregates.*;
import org.factcast.factus.Factus;
import org.factcast.factus.event.EventObject;
import org.factcast.factus.lock.LockedOnSpecs;
import org.factcast.factus.lock.LockedOperationAbortedException;
import org.factcast.factus.lock.RetryableTransaction;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

@Service
@RequiredArgsConstructor
public class PetClinicCommands {
  private final Factus factus;
  private final Clock clock;
  private final VetIndex vetIndex;

  // Changes publish events. Only the aggregate handlers update domain state.

  // Owners

  public UUID registerOwner(@NonNull OwnerDetails details) {
    UUID ownerId = UUID.randomUUID();
    factus.publish(Owner.register(ownerId, details));
    return ownerId;
  }

  public void editOwner(UUID ownerId, @NonNull OwnerDetails details) {
    try {
      factus
          .withLockOn(Owner.class, ownerId)
          .attempt(
              (owner, tx) -> {
                if (owner.deleted()) throw new NoSuchElementException();
                tx.publish(owner.changeDetails(details));
              });
    } catch (IllegalArgumentException | LockedOperationAbortedException failure) {
      throw commandFailure(failure);
    }
  }

  public void deleteOwner(UUID ownerId) {
    transact(
        lock(ownerId),
        tx -> {
          var owner = require(tx, Owner.class, ownerId);
          for (UUID id : owner.petIds()) {
            deletePet(tx, require(tx, Pet.class, id));
          }
          tx.publish(new OwnerDeletedV1(ownerId));
        });
  }

  // Pets

  public UUID registerPet(UUID ownerId, @NonNull PetDetails details) {
    UUID petId = UUID.randomUUID();
    publish(
        petDetailsLock(ownerId, petId, details.petTypeId()),
        tx -> {
          var event = Pet.register(ownerId, petId, details, today());
          checkPetTypeAndName(tx, ownerId, petId, details);
          return event;
        });
    return petId;
  }

  public void editPet(@NonNull UUID ownerId, UUID petId, @NonNull PetDetails details) {
    publish(
        petDetailsLock(ownerId, petId, details.petTypeId()),
        tx -> {
          Pet pet = require(tx, Pet.class, petId);
          pet.requireOwner(ownerId);
          var event = pet.changeDetails(details, today());
          checkPetTypeAndName(tx, ownerId, petId, details);
          return event;
        });
  }

  /**
   * Transfers a pet from the owner shown on the form to the selected new owner. Each Factus attempt
   * checks the original owner ID against the current pet and verifies that the receiving owner
   * still exists and can take a pet with this name.
   *
   * <p>Alice asks to transfer Max from John to Peter. If Bob has already transferred Max to Mary,
   * Alice's request must fail. A retry must never turn it into a transfer from Mary to Peter.
   *
   * <p>If Max has since returned to John, the ownership precondition holds again. Checking the last
   * ownership fact ID would reject Alice's request even though John owns Max again. The expected
   * owner ID expresses exactly what Alice needs to be true at the time of transfer.
   *
   * @param petId pet to transfer
   * @param previousOwnerId owner the caller expects the pet to belong to
   * @param newOwnerId intended recipient
   */
  public void transferOwnership(UUID petId, UUID previousOwnerId, UUID newOwnerId) {
    publish(
        lock(petId, newOwnerId),
        tx -> {
          Pet pet = require(tx, Pet.class, petId);
          var event = pet.transferOwnership(previousOwnerId, newOwnerId, today());
          require(tx, Owner.class, newOwnerId);
          checkPetName(tx.fetch(PetIndex.class), newOwnerId, petId, pet.details().name());
          return event;
        });
  }

  public void recordPetDeath(UUID petId, @NonNull LocalDate diedOn) {
    // Pet handles VisitCompleted, so a concurrent completion makes Factus retry the date check.
    try {
      factus
          .withLockOn(Pet.class, petId)
          .attempt(
              (pet, tx) -> {
                if (pet.deleted()) throw new NoSuchElementException();
                tx.publish(pet.recordDeath(diedOn, today()));
              });
    } catch (IllegalArgumentException | LockedOperationAbortedException failure) {
      throw commandFailure(failure);
    }
  }

  public void deletePet(UUID petId) {
    try {
      factus
          .withLockOn(Pet.class, petId)
          .attempt(
              (pet, tx) -> {
                if (pet.deleted()) throw new NoSuchElementException();
                deletePet(tx, pet);
              });
    } catch (IllegalArgumentException | LockedOperationAbortedException failure) {
      throw commandFailure(failure);
    }
  }

  private void deletePet(RetryableTransaction tx, Pet pet) {
    for (UUID id : pet.visitIds()) {
      tx.publish(new VisitDeletedV1(pet.ownerId(), pet.petId(), id));
    }
    tx.publish(new PetDeletedV1(pet.ownerId(), pet.petId()));
  }

  private LockedOnSpecs petDetailsLock(UUID ownerId, UUID petId, UUID typeId) {
    // A rename keeps the reference valid. Only deletion of the selected type invalidates it.
    if (typeId == null) return lock(ownerId, petId); // Pet reports the missing type in the attempt.
    return factus.withLockOn(
        FactSpec.ns("petclinic").aggId(ownerId),
        FactSpec.ns("petclinic").aggId(petId),
        FactSpec.from(PetTypeDeletedV1.class).aggId(typeId));
  }

  private void checkPetTypeAndName(
      RetryableTransaction tx, UUID ownerId, UUID petId, PetDetails details) {
    var pets = tx.fetch(PetIndex.class);
    Assert.isTrue(
        pets.hasType(details.petTypeId()),
        "Unknown pet type. The pet type catalog may have changed.");
    require(tx, Owner.class, ownerId);
    checkPetName(pets, ownerId, petId, details.name());
  }

  private void checkPetName(PetIndex pets, UUID ownerId, UUID petId, String name) {
    Assert.isTrue(!pets.nameTaken(ownerId, petId, name), "Owner already has a pet with that name");
  }

  // Visits

  public UUID addVisit(
      @NonNull UUID expectedOwnerId, UUID petId, @NonNull LocalDate visitDate, String description) {
    UUID visitId = UUID.randomUUID();
    try {
      factus
          .withLockOn(Pet.class, petId)
          .attempt(
              (pet, tx) -> {
                if (pet.deleted()) throw new NoSuchElementException();
                // Recheck the form's owner on every retry in case the pet was transferred.
                pet.requireOwner(expectedOwnerId);
                pet.requireLiving();
                pet.requireVisitDate(visitDate);
                tx.publish(Visit.book(pet.ownerId(), petId, visitId, visitDate, description));
              });
    } catch (IllegalArgumentException | LockedOperationAbortedException failure) {
      throw commandFailure(failure);
    }
    return visitId;
  }

  public void changeVisitDescription(UUID petId, UUID visitId, String description) {
    publishVisitChange(
        petId, visitId, (visit, pet) -> visit.changeDescription(pet.ownerId(), description));
  }

  public void rescheduleVisit(UUID petId, UUID visitId, @NonNull LocalDate newDate) {
    publishVisitChange(
        petId,
        visitId,
        (visit, pet) -> {
          pet.requireLiving();
          return visit.reschedule(pet.ownerId(), newDate, today());
        });
  }

  public void cancelVisit(UUID petId, UUID visitId) {
    publishVisitChange(petId, visitId, (visit, pet) -> visit.cancel(pet.ownerId(), today()));
  }

  public void completeVisit(UUID petId, UUID visitId, @NonNull LocalDate completedOn) {
    publishVisitChange(
        petId,
        visitId,
        (visit, pet) -> {
          visit.requireOpen();
          return pet.completeVisit(visit.visitId(), completedOn, today());
        });
  }

  public void deleteVisit(UUID petId, UUID visitId) {
    publishVisitChange(
        petId,
        visitId,
        (visit, pet) -> new VisitDeletedV1(pet.ownerId(), pet.petId(), visit.visitId()));
  }

  // All visit events carry the pet ID, so a transfer or death also triggers a retry.
  private void publishVisitChange(
      @NonNull UUID petId, UUID visitId, BiFunction<Visit, Pet, EventObject> change) {
    publish(
        lock(petId),
        tx -> {
          Visit visit = require(tx, Visit.class, visitId);
          // The form supplies the lock ID. Verify it covers this visit before publishing.
          if (!petId.equals(visit.petId())) throw new NoSuchElementException();
          return change.apply(visit, require(tx, Pet.class, petId));
        });
  }

  // Pet types

  public UUID addPetType(String name) {
    UUID id = UUID.randomUUID();
    var event = PetType.add(id, name);
    publish(
        petTypeNamesLock(),
        tx -> {
          Assert.isTrue(
              !tx.fetch(PetIndex.class).typeNameTaken(id, event.name()), "Pet type already exists");
          return event;
        });
    return id;
  }

  public void renamePetType(UUID id, String name) {
    transact(
        petTypeNamesLock(),
        tx -> {
          var type = require(tx, PetType.class, id);
          var event = type.rename(name);
          if (type.name().equals(event.name())) return;
          Assert.isTrue(
              !tx.fetch(PetIndex.class).typeNameTaken(id, event.name()), "Pet type already exists");
          tx.publish(event);
        });
  }

  public void deletePetType(UUID id) {
    // Both registration and reassignment carry the selected type ID, so either can trigger a retry.
    publish(
        lock(id),
        tx -> {
          require(tx, PetType.class, id);
          Assert.isTrue(!tx.fetch(PetIndex.class).typeInUse(id), "Pet type is in use");
          return new PetTypeDeletedV1(id);
        });
  }

  // Only catalog events can change which type names are available.
  private LockedOnSpecs petTypeNamesLock() {
    return factus.withLockOn(
        FactSpec.from(PetTypeAddedV1.class),
        FactSpec.from(PetTypeRenamedV1.class),
        FactSpec.from(PetTypeDeletedV1.class));
  }

  // Veterinarians and specialties

  public UUID registerVet(String firstName, String lastName) {
    return registerVet(firstName, lastName, Set.of());
  }

  public UUID registerVet(String firstName, String lastName, Set<UUID> specialties) {
    UUID id = UUID.randomUUID();
    var event = Vet.register(id, firstName, lastName);
    changeDirectory(
        (index, tx) -> {
          // tx.publish queues events for this attempt. FactCast stores them atomically on
          // success, so a failed specialty check cannot leave a partially registered vet.
          tx.publish(event);
          for (UUID specialtyId : specialties) {
            requireSpecialty(index, specialtyId);
            tx.publish(new SpecialtyAssignedToVetV1(id, specialtyId));
          }
        });
    return id;
  }

  public void renameVet(UUID vetId, String firstName, String lastName) {
    // Renaming leaves specialty assignments untouched, even if they changed since opening the form.
    changeDirectory(
        (index, tx) -> tx.publish(require(tx, Vet.class, vetId).rename(firstName, lastName)));
  }

  public void deleteVet(UUID id) {
    changeDirectory(
        (index, tx) -> {
          require(tx, Vet.class, id);
          tx.publish(new VetDeletedV1(id));
        });
  }

  public UUID addSpecialty(String name) {
    UUID id = UUID.randomUUID();
    var event = Specialty.add(id, name);
    changeDirectory(
        (index, tx) -> {
          Assert.isTrue(!index.specialtyNameTaken(id, event.name()), "Specialty already exists");
          tx.publish(event);
        });
    return id;
  }

  public void renameSpecialty(UUID id, String name) {
    changeDirectory(
        (index, tx) -> {
          var specialty = require(tx, Specialty.class, id);
          var event = specialty.rename(name);
          if (specialty.name().equals(event.name())) return;
          Assert.isTrue(!index.specialtyNameTaken(id, event.name()), "Specialty already exists");
          tx.publish(event);
        });
  }

  public void deleteSpecialty(UUID id) {
    changeDirectory(
        (index, tx) -> {
          require(tx, Specialty.class, id);
          Assert.isTrue(!index.specialtyInUse(id), "Specialty is in use");
          tx.publish(new SpecialtyDeletedV1(id));
        });
  }

  public void assignSpecialtyToVet(UUID vetId, UUID specialtyId) {
    changeDirectory(
        (index, tx) -> {
          Vet vet = require(tx, Vet.class, vetId);
          requireSpecialty(index, specialtyId);
          tx.publish(vet.assignSpecialty(specialtyId));
        });
  }

  public void removeSpecialtyFromVet(UUID vetId, UUID specialtyId) {
    changeDirectory(
        (index, tx) -> tx.publish(require(tx, Vet.class, vetId).removeSpecialty(specialtyId)));
  }

  private static void requireSpecialty(VetIndex index, UUID specialtyId) {
    Assert.isTrue(
        specialtyId != null && index.hasSpecialty(specialtyId),
        "This specialty is no longer available.");
  }

  private void changeDirectory(BiConsumer<VetIndex, RetryableTransaction> change) {
    // Factus derives the lock from the index's handlers and updates it before each attempt.
    try {
      factus.withLockOn(vetIndex).attempt(change);
    } catch (LockedOperationAbortedException failure) {
      throw commandFailure(failure);
    }
  }

  // Users

  /**
   * Demonstrates how optimistic locking enforces the business rule that usernames must be unique.
   * User creation exists solely for this example. PetClinic has no sign-in feature.
   *
   * <p>Factus may execute the {@code attempt} callback more than once for a single request. If
   * another registration commits between the username check and publication, Factus refreshes
   * {@link UserIndex} and retries. Each attempt checks the username again and rejects a duplicate
   * before publishing {@link UserCreatedV1}.
   */
  // tag::create-user[]
  public void createUser(String username) {
    Assert.hasText(username, "Username is required");
    // Build the event once so a retry keeps the original user ID.
    var event =
        UserCreatedV1.builder().userId(UUID.randomUUID()).username(username.strip()).build();

    // Concurrent registrations have different IDs, so recheck the shared index on each attempt.
    try {
      factus
          .withLockOn(UserIndex.class)
          .attempt(
              (users, tx) -> {
                Assert.isTrue(!users.contains(event.username()), "Username already exists");
                tx.publish(event);
              });
    } catch (LockedOperationAbortedException failure) {
      throw commandFailure(failure);
    }
  }

  // end::create-user[]

  // Shared helpers

  private static <A extends ClinicAggregate> A require(
      RetryableTransaction tx, Class<A> type, UUID id) {
    return tx.find(type, id)
        .filter(record -> !record.deleted())
        .orElseThrow(NoSuchElementException::new);
  }

  private LocalDate today() {
    return LocalDate.now(clock);
  }

  private LockedOnSpecs lock(UUID... ids) {
    // Each ID gets its own spec so a change to any one of them triggers a retry.
    return factus.withLockOn(
        Arrays.stream(ids).map(id -> FactSpec.ns("petclinic").aggId(id)).toList());
  }

  private void publish(LockedOnSpecs lock, Function<RetryableTransaction, EventObject> change) {
    transact(lock, tx -> tx.publish(change.apply(tx)));
  }

  private void transact(LockedOnSpecs lock, Consumer<RetryableTransaction> change) {
    try {
      lock.attempt(change);
    } catch (LockedOperationAbortedException failure) {
      throw commandFailure(failure);
    }
  }

  private static RuntimeException commandFailure(RuntimeException failure) {
    // withLockOn(Class, id) rejects an unknown ID before the attempt. Inside the attempt,
    // Factus wraps validation failures in LockedOperationAbortedException.
    if (failure instanceof IllegalArgumentException) return new NoSuchElementException(failure);

    // Report invalid input consistently whether validation needed the current records or not.
    var cause = NestedExceptionUtils.getMostSpecificCause(failure);
    if (cause instanceof NoSuchElementException missing) return missing;
    if (cause instanceof IllegalArgumentException invalid) return invalid;
    return failure;
  }
}
