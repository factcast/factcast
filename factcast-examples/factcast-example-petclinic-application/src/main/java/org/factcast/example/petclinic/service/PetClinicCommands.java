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
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.factcast.core.Fact;
import org.factcast.core.spec.FactSpec;
import org.factcast.example.petclinic.domain.OwnerDetails;
import org.factcast.example.petclinic.domain.PetDetails;
import org.factcast.example.petclinic.events.*;
import org.factcast.example.petclinic.projections.*;
import org.factcast.example.petclinic.projections.aggregates.*;
import org.factcast.factus.Factus;
import org.factcast.factus.ProjectionAccessor;
import org.factcast.factus.event.EventObject;
import org.factcast.factus.lock.LockedOnSpecs;
import org.factcast.factus.lock.LockedOperationAbortedException;
import org.factcast.factus.lock.RetryableTransaction;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

@Service
@RequiredArgsConstructor
public class PetClinicCommands {
  private static final Pbkdf2PasswordEncoder PASSWORDS =
      new Pbkdf2PasswordEncoder(
          "", 16, 600000, Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);
  private final Factus factus;
  private final Clock clock;
  private final PetIndex petIndex;

  // Changes publish events. Only the aggregate handlers update domain state.
  public UUID registerOwner(@NonNull OwnerDetails details) {
    UUID ownerId = UUID.randomUUID();
    factus.publish(
        OwnerRegisteredV1.builder()
            .ownerId(ownerId)
            .firstName(details.firstName())
            .lastName(details.lastName())
            .address(details.address())
            .city(details.city())
            .telephone(details.telephone())
            .build());
    return ownerId;
  }

  public void editOwner(UUID ownerId, @NonNull OwnerDetails details) {
    publish(
        lock(ownerId),
        tx -> {
          require(tx, Owner.class, ownerId);
          return OwnerDetailsChangedV1.builder()
              .ownerId(ownerId)
              .firstName(details.firstName())
              .lastName(details.lastName())
              .address(details.address())
              .city(details.city())
              .telephone(details.telephone())
              .build();
        });
  }

  public UUID registerPet(UUID ownerId, @NonNull PetDetails details) {
    return registerPet(ownerId, null, details);
  }

  public UUID registerPet(UUID ownerId, UUID typeId, PetDetails details) {
    UUID petId = UUID.randomUUID();
    publish(
        petDetailsLock(ownerId),
        tx -> {
          checkPetDetails(tx, ownerId, petId, typeId, details);
          return PetRegisteredV1.builder()
              .ownerId(ownerId)
              .petId(petId)
              .name(details.name())
              .birthDate(details.birthDate())
              .petType(details.petType())
              .build();
        });
    return petId;
  }

  public void editPet(UUID petId, @NonNull PetDetails details) {
    editPet(null, petId, null, details);
  }

  public void editPet(UUID expectedOwner, UUID petId, UUID typeId, PetDetails details) {
    UUID ownerId = require(factus, Pet.class, petId).ownerId();
    if (expectedOwner != null && !expectedOwner.equals(ownerId)) throw new NoSuchElementException();
    publish(
        petDetailsLock(ownerId),
        tx -> {
          Pet pet = require(tx, Pet.class, petId);
          Assert.isTrue(ownerId.equals(pet.ownerId()), "Ownership changed while editing the pet");
          Assert.isTrue(
              !pet.deceased() || !details.birthDate().isAfter(pet.diedOn()),
              "Birth date follows death");
          checkPetDetails(tx, ownerId, petId, typeId, details);
          return PetDetailsChangedV1.builder()
              .ownerId(pet.ownerId())
              .petId(petId)
              .name(details.name())
              .birthDate(details.birthDate())
              .petType(details.petType())
              .build();
        });
  }

  public void transferOwnership(UUID petId, UUID newOwnerId) {
    publish(
        lock(petId, newOwnerId),
        tx -> {
          Pet pet = require(tx, Pet.class, petId);
          pet.requireLiving();
          Assert.isTrue(!pet.ownerId().equals(newOwnerId), "Choose a different owner");
          checkPetName(tx, newOwnerId, petId, pet.details().name());
          return PetOwnershipTransferredV1.builder()
              .petId(petId)
              .previousOwnerId(pet.ownerId())
              .newOwnerId(newOwnerId)
              .transferredOn(today())
              .build();
        });
  }

  public void recordPetDeath(UUID petId, @NonNull LocalDate diedOn) {
    publish(
        lock(petId),
        tx -> {
          Pet pet = require(tx, Pet.class, petId);
          pet.requireLiving();
          Assert.isTrue(
              !diedOn.isBefore(pet.details().birthDate()) && !diedOn.isAfter(today()),
              "Date of death must be between birth and today");
          return PetDeceasedV1.builder().ownerId(pet.ownerId()).petId(petId).diedOn(diedOn).build();
        });
  }

  public UUID bookVisit(UUID petId, @NonNull LocalDate visitDate, String description) {
    Assert.isTrue(visitDate.isAfter(today()), "Visit date must be in the future");
    return addVisit(null, petId, visitDate, description);
  }

  public UUID addVisit(UUID ownerId, UUID petId, LocalDate visitDate, String description) {
    Assert.hasText(description, "A reason for the visit is required");
    UUID visitId = UUID.randomUUID();
    publish(
        lock(petId),
        tx -> {
          Pet pet = require(tx, Pet.class, petId);
          if (ownerId != null && !ownerId.equals(pet.ownerId())) throw new NoSuchElementException();
          pet.requireLiving();
          checkVisitDate(pet, visitDate);
          return VisitBookedV1.builder()
              .ownerId(pet.ownerId())
              .petId(petId)
              .visitId(visitId)
              .visitDate(visitDate)
              .description(description)
              .build();
        });
    return visitId;
  }

  public void rescheduleVisit(UUID visitId, @NonNull LocalDate newDate) {
    publishVisitChange(
        visitId,
        (visit, pet) -> {
          pet.requireLiving();
          Assert.isTrue(newDate.isAfter(today()), "Visit date must be in the future");
          Assert.isTrue(!newDate.equals(visit.visitDate()), "Visit date is unchanged");
          return VisitRescheduledV1.builder()
              .ownerId(pet.ownerId())
              .petId(pet.petId())
              .visitId(visitId)
              .previousVisitDate(visit.visitDate())
              .newVisitDate(newDate)
              .build();
        });
  }

  public void cancelVisit(UUID visitId) {
    publishVisitChange(
        visitId,
        (visit, pet) -> {
          return VisitCancelledV1.builder()
              .ownerId(pet.ownerId())
              .petId(pet.petId())
              .visitId(visitId)
              .cancelledOn(today())
              .build();
        });
  }

  public void completeVisit(UUID visitId, @NonNull LocalDate completedOn) {
    publishVisitChange(
        visitId,
        (visit, pet) -> {
          Assert.isTrue(!completedOn.isAfter(today()), "A visit cannot be completed in the future");
          Assert.isTrue(!completedOn.isBefore(pet.details().birthDate()), "Visit predates birth");
          Assert.isTrue(
              !pet.deceased() || !completedOn.isAfter(pet.diedOn()), "Visit follows death");
          return VisitCompletedV1.builder()
              .ownerId(pet.ownerId())
              .petId(pet.petId())
              .visitId(visitId)
              .completedOn(completedOn)
              .build();
        });
  }

  public UUID addPetType(String name) {
    Assert.hasText(name, "Pet type is required");
    UUID id = UUID.randomUUID();
    publish(
        catalogLock(),
        tx -> {
          Assert.isTrue(!tx.fetch(PetTypeCatalog.class).contains(name), "Pet type already exists");
          return PetTypeAddedV1.builder().petTypeId(id).name(name).build();
        });
    return id;
  }

  public UUID registerVet(String firstName, String lastName) {
    return registerVet(firstName, lastName, Set.of());
  }

  public UUID addSpecialty(String name) {
    Assert.hasText(name, "Specialty is required");
    UUID id = UUID.randomUUID();
    publish(
        catalogLock(),
        tx -> {
          Assert.isTrue(
              !tx.fetch(SpecialtyCatalog.class).contains(name), "Specialty already exists");
          return SpecialtyAddedV1.builder().specialtyId(id).name(name).build();
        });
    return id;
  }

  public void assignSpecialtyToVet(UUID vetId, UUID specialtyId) {
    publish(
        lock(vetId, specialtyId),
        tx -> {
          Vet vet = require(tx, Vet.class, vetId);
          require(tx, Specialty.class, specialtyId);
          Assert.isTrue(!vet.specialtyIds().contains(specialtyId), "Specialty already assigned");
          return SpecialtyAssignedToVetV1.builder().vetId(vetId).specialtyId(specialtyId).build();
        });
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

  public void deletePet(UUID petId) {
    transact(lock(petId), tx -> deletePet(tx, require(tx, Pet.class, petId)));
  }

  private void deletePet(RetryableTransaction tx, Pet pet) {
    for (UUID id : pet.visitIds()) {
      tx.publish(new VisitDeletedV1(pet.ownerId(), pet.petId(), id));
    }
    tx.publish(new PetDeletedV1(pet.ownerId(), pet.petId()));
  }

  public void deleteVisit(UUID id) {
    UUID petId = require(factus, Visit.class, id).petId();
    publish(
        lock(petId),
        tx -> {
          require(tx, Visit.class, id);
          return new VisitDeletedV1(require(tx, Pet.class, petId).ownerId(), petId, id);
        });
  }

  public void editVisit(UUID id, LocalDate date, String description) {
    Assert.hasText(description, "A reason for the visit is required");
    UUID petId = require(factus, Visit.class, id).petId();
    publish(
        lock(petId),
        tx -> {
          require(tx, Visit.class, id);
          Pet pet = require(tx, Pet.class, petId);
          checkVisitDate(pet, date);
          return new VisitDetailsChangedV1(pet.ownerId(), petId, id, date, description);
        });
  }

  private static void checkVisitDate(Pet pet, LocalDate date) {
    Assert.isTrue(!date.isBefore(pet.details().birthDate()), "Visit predates birth");
    Assert.isTrue(!pet.deceased() || !date.isAfter(pet.diedOn()), "Visit follows death");
  }

  // Catalog changes must also see concurrent changes to the records using these names.
  private LockedOnSpecs catalogLock() {
    return factus.withLockOn(FactSpec.ns("petclinic"));
  }

  public void renamePetType(UUID id, String name) {
    Assert.hasText(name, "Pet type is required");
    transact(
        catalogLock(),
        tx -> {
          String old = require(tx, PetType.class, id).name();
          if (old.equals(name)) return;
          Assert.isTrue(!tx.fetch(PetTypeCatalog.class).contains(name), "Pet type already exists");
          tx.publish(new PetTypeRenamedV1(id, name));
          // PetRegisteredV1 stores the name. Update affected pets in the same publication.
          for (UUID petId : tx.fetch(PetTypeUsage.class).petsOfType(old)) {
            var pet = require(tx, Pet.class, petId);
            var details = pet.details();
            tx.publish(
                new PetDetailsChangedV1(
                    pet.ownerId(), petId, details.name(), details.birthDate(), name));
          }
        });
  }

  public void deletePetType(UUID id) {
    publish(
        catalogLock(),
        tx -> {
          String name = require(tx, PetType.class, id).name();
          Assert.isTrue(
              tx.fetch(PetTypeUsage.class).petsOfType(name).isEmpty(), "Pet type is in use");
          return new PetTypeDeletedV1(id);
        });
  }

  public void renameSpecialty(UUID id, String name) {
    Assert.hasText(name, "Specialty is required");
    publish(
        catalogLock(),
        tx -> {
          var old = require(tx, Specialty.class, id).name();
          Assert.isTrue(
              name.equals(old) || !tx.fetch(SpecialtyCatalog.class).contains(name),
              "Specialty already exists");
          return new SpecialtyRenamedV1(id, name);
        });
  }

  public void deleteSpecialty(UUID id) {
    publish(
        catalogLock(),
        tx -> {
          require(tx, Specialty.class, id);
          Assert.isTrue(!tx.fetch(SpecialtyCatalog.class).inUse(id), "Specialty is in use");
          return new SpecialtyDeletedV1(id);
        });
  }

  public UUID registerVet(String firstName, String lastName, Set<UUID> specialties) {
    Assert.hasText(firstName, "First name is required");
    Assert.hasText(lastName, "Last name is required");
    UUID id = UUID.randomUUID();
    transact(
        catalogLock(),
        tx -> {
          tx.publish(new VetRegisteredV1(id, firstName, lastName));
          for (UUID specialtyId : specialties) {
            require(tx, Specialty.class, specialtyId);
            tx.publish(new SpecialtyAssignedToVetV1(id, specialtyId));
          }
        });
    return id;
  }

  public void editVet(UUID id, String firstName, String lastName, Set<UUID> specialties) {
    Assert.hasText(firstName, "First name is required");
    Assert.hasText(lastName, "Last name is required");
    publish(
        catalogLock(),
        tx -> {
          require(tx, Vet.class, id);
          specialties.forEach(specialty -> require(tx, Specialty.class, specialty));
          return new VetDetailsChangedV1(id, firstName, lastName, specialties);
        });
  }

  public void deleteVet(UUID id) {
    publish(
        lock(id),
        tx -> {
          require(tx, Vet.class, id);
          return new VetDeletedV1(id);
        });
  }

  /**
   * Demonstrates how optimistic locking enforces the business rule that usernames must be unique.
   * User creation exists solely for this example. PetClinic has no sign-in feature.
   *
   * <p>Factus may execute the {@code attempt} callback more than once for a single request. If
   * another registration commits between the username check and publication, Factus refreshes
   * {@link UserIndex} and retries. Each attempt checks the username again and rejects a duplicate
   * before publishing {@link UserCreatedV1}.
   */
  public void createUser(String username, String password, boolean enabled, Set<String> roles) {
    Assert.hasText(username, "Username is required");
    // Keep the user ID and the expensive password hash stable across retries.
    String verifier = password == null ? null : "{pbkdf2}" + PASSWORDS.encode(password);
    var event =
        UserCreatedV1.builder()
            .userId(UUID.randomUUID())
            .username(username)
            .passwordHash(verifier)
            .enabled(enabled)
            .roles(roles)
            .build();

    // Concurrent registrations have different IDs, so recheck the shared index on each attempt.
    try {
      factus
          .withLockOn(UserIndex.class)
          .attempt(
              (users, tx) -> {
                Assert.isTrue(!users.contains(username), "Username already exists");
                tx.publish(event);
              });
    } catch (LockedOperationAbortedException failure) {
      throw commandFailure(failure);
    }
  }

  private static <A extends ClinicAggregate> A require(
      ProjectionAccessor source, Class<A> type, UUID id) {
    return source
        .find(type, id)
        .filter(record -> !record.deleted())
        .orElseThrow(NoSuchElementException::new);
  }

  private LockedOnSpecs petDetailsLock(UUID ownerId) {
    return factus.withLockOn(
        FactSpec.ns("petclinic").aggId(ownerId),
        FactSpec.from(PetTypeRenamedV1.class),
        FactSpec.from(PetTypeDeletedV1.class));
  }

  private LocalDate today() {
    return LocalDate.now(clock);
  }

  private void checkPetDetails(
      RetryableTransaction tx, UUID ownerId, UUID petId, UUID typeId, PetDetails details) {
    Assert.isTrue(!details.birthDate().isAfter(today()), "Birth date cannot be in the future");
    var types = tx.fetch(PetTypeCatalog.class);
    Assert.isTrue(
        typeId == null
            ? types.contains(details.petType())
            : details.petType().equals(types.all().get(typeId)),
        "Unknown pet type");
    checkPetName(tx, ownerId, petId, details.name());
  }

  private void checkPetName(RetryableTransaction tx, UUID ownerId, UUID petId, String name) {
    Owner owner = require(tx, Owner.class, ownerId);
    boolean taken =
        owner.petIds().stream()
            .filter(id -> !id.equals(petId))
            .map(id -> require(tx, Pet.class, id).details().name())
            .anyMatch(existing -> existing.strip().equalsIgnoreCase(name.strip()));
    Assert.isTrue(!taken, "Owner already has a pet with that name");
  }

  private void publishVisitChange(UUID visitId, BiFunction<Visit, Pet, EventObject> change) {
    // All visit events include the pet ID, which also covers a transfer or death during the change.
    UUID petId = require(factus, Visit.class, visitId).petId();
    publish(
        lock(petId),
        tx -> {
          Visit visit = require(tx, Visit.class, visitId);
          visit.requireOpen();
          return change.apply(visit, require(tx, Pet.class, petId));
        });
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
      List<Fact> published = lock.attempt(change, Function.identity());
      petIndex.awaitPublished(published);
    } catch (LockedOperationAbortedException failure) {
      throw commandFailure(failure);
    }
  }

  private static RuntimeException commandFailure(LockedOperationAbortedException failure) {
    // Report invalid input consistently whether validation needed the current records or not.
    var cause = NestedExceptionUtils.getMostSpecificCause(failure);
    if (cause instanceof NoSuchElementException missing) return missing;
    if (cause instanceof IllegalArgumentException invalid) return invalid;
    return failure;
  }
}
