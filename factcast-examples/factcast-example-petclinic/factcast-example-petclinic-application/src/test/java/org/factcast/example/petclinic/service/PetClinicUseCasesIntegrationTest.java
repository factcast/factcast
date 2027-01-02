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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.factcast.core.Fact;
import org.factcast.core.FactCast;
import org.factcast.core.FactValidationException;
import org.factcast.core.spec.FactSpec;
import org.factcast.core.subscription.SubscriptionRequest;
import org.factcast.example.petclinic.PetClinicTestApplication;
import org.factcast.example.petclinic.domain.OwnerDetails;
import org.factcast.example.petclinic.domain.PetDetails;
import org.factcast.example.petclinic.events.*;
import org.factcast.example.petclinic.projections.*;
import org.factcast.example.petclinic.projections.aggregates.*;
import org.factcast.example.petclinic.service.views.OwnerView;
import org.factcast.example.petclinic.service.views.PetHistory;
import org.factcast.example.petclinic.service.views.PetSummary;
import org.factcast.example.petclinic.service.views.PetView;
import org.factcast.example.petclinic.service.views.SpecialtyView;
import org.factcast.example.petclinic.service.views.VetView;
import org.factcast.example.petclinic.service.views.VisitSummary;
import org.factcast.example.petclinic.service.views.VisitView;
import org.factcast.factus.Factus;
import org.factcast.factus.ProjectionAccessor;
import org.factcast.factus.event.EventObject;
import org.factcast.factus.projection.AggregateUtil;
import org.factcast.factus.projector.ProjectorFactory;
import org.factcast.factus.projector.ReflectionUtils;
import org.factcast.factus.snapshot.SnapshotCache;
import org.factcast.factus.snapshot.SnapshotIdentifier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ConfigurableApplicationContext;

@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PetClinicUseCasesIntegrationTest {
  private static final LocalDate TODAY = LocalDate.of(2026, 5, 1);
  private static final OwnerDetails LEE =
      new OwnerDetails("Pat", "Lee", "1 Main St", "Madison", "5551234567");
  private ConfigurableApplicationContext context;
  private PetClinicCommands commands;
  private PetClinicQueries queries;
  private UUID dogTypeId;
  private UUID catTypeId;

  @BeforeAll
  void startClinic() {
    context = PetClinicTestApplication.start(Duration.ofMillis(500));
    commands = commandsOn(TODAY);
    queries = context.getBean(PetClinicQueries.class);
    dogTypeId = commands.addPetType("dog");
    catTypeId = commands.addPetType("cat");
  }

  @AfterAll
  void stopClinic() {
    if (context != null) {
      context.close();
    }
  }

  private PetClinicCommands commandsOn(LocalDate date) {
    return commandsWith(context.getBean(Factus.class), date);
  }

  private PetClinicCommands commandsWith(Factus factus, LocalDate date) {
    Clock clock = Clock.fixed(date.atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    return new PetClinicCommands(factus, clock, context.getBean(VetIndex.class));
  }

  private PetClinicQueries queriesWith(ProjectionAccessor projections) {
    return queriesWith(projections, context.getBean(VisitIndex.class));
  }

  private PetClinicQueries queriesWith(ProjectionAccessor projections, VisitIndex visits) {
    return new PetClinicQueries(
        projections,
        context.getBean(VetIndex.class),
        context.getBean(PetTypeCatalog.class),
        visits);
  }

  private List<Fact> events() {
    var facts = new ArrayList<Fact>();
    var request = SubscriptionRequest.catchup(FactSpec.ns("petclinic")).fromScratch();
    context.getBean(FactCast.class).subscribe(request, facts::add).awaitComplete();
    return facts;
  }

  @Test
  void rejectsTheDuplicateWhenAnotherRequestClaimsTheUsernameFirst() {
    int before = events().size();
    var factus = spy(context.getBean(Factus.class));
    var delayed = registerBeforeFirstWrite(factus, "alex");

    assertThatIllegalArgumentException()
        .isThrownBy(() -> delayed.createUser("alex"))
        .withMessage("Username already exists");

    var after = events();
    assertThat(after).hasSize(before + 1);
    assertThat(after.getLast().type()).isEqualTo("UserCreated");
    var rejected = ArgumentCaptor.forClass(UserCreatedV1.class);
    verify(factus).toFact(rejected.capture());
    assertThat(after.getLast().aggIds()).doesNotContain(rejected.getValue().userId());
    assertThat(factus.fetch(UserIndex.class).contains("alex")).isTrue();
  }

  @Test
  void retriesTheSameRegistrationWhenAnotherRequestClaimsADifferentUsername() {
    int before = events().size();
    var factus = spy(context.getBean(Factus.class));
    var delayed = registerBeforeFirstWrite(factus, "jamie");

    delayed.createUser("robin");

    var attempts = ArgumentCaptor.forClass(UserCreatedV1.class);
    verify(factus, times(2)).toFact(attempts.capture());
    assertThat(attempts.getAllValues()).containsOnly(attempts.getValue());
    assertThat(events()).hasSize(before + 2);
    var users = factus.fetch(UserIndex.class);
    assertThat(users.contains("jamie")).isTrue();
    assertThat(users.contains("robin")).isTrue();
  }

  private PetClinicCommands registerBeforeFirstWrite(Factus delayed, String username) {
    return beforeFirstWrite(delayed, UserCreatedV1.class, () -> commands.createUser(username));
  }

  private PetClinicCommands beforeFirstWrite(
      Factus delayed, Class<? extends EventObject> eventType, Runnable competingCommand) {
    // Let another command commit between the first decision and its conditional write.
    doAnswer(
            call -> {
              CompletableFuture.runAsync(competingCommand).get(10, TimeUnit.SECONDS);
              return call.callRealMethod();
            })
        .doCallRealMethod()
        .when(delayed)
        .toFact(any(eventType));
    return commandsWith(delayed, TODAY);
  }

  @Test
  void replaysHistoricalDetailsWithoutApplyingTodaysCommandRules() {
    // Feed the old payloads straight to the projectors. New writes must pass the stricter schemas.
    var factus = context.getBean(Factus.class);
    var projectors = context.getBean(ProjectorFactory.class);
    UUID ownerId = UUID.randomUUID();
    UUID petId = UUID.randomUUID();
    UUID typeId = UUID.randomUUID();
    var ownerRegistered =
        factus.toFact(
            new OwnerRegisteredV1(ownerId, "Pat", "Lee", "1 Main St", "  ", "5551234567"));
    var typeAdded = factus.toFact(new PetTypeAddedV1(typeId, "cat"));
    var petRegistered = factus.toFact(new PetRegisteredV1(ownerId, petId, "  ", TODAY, typeId));
    var transferred = factus.toFact(new PetOwnershipTransferredV1(ownerId, ownerId, petId, TODAY));

    var owner = new Owner();
    AggregateUtil.aggregateId(owner, ownerId);
    var pet = new Pet();
    AggregateUtil.aggregateId(pet, petId);
    var owners = ReflectionUtils.instantiate(OwnerIndex.class);
    var pets = ReflectionUtils.instantiate(PetIndex.class);
    projectors.create(owner).apply(List.of(ownerRegistered, petRegistered, transferred));
    projectors.create(pet).apply(List.of(petRegistered, transferred));
    projectors.create(owners).apply(List.of(ownerRegistered));
    projectors.create(pets).apply(List.of(typeAdded, petRegistered, transferred));

    assertThat(owner.details().city()).isEqualTo("  ");
    assertThat(owner.petIds()).containsExactly(petId);
    assertThat(pet.details().name()).isEqualTo("  ");
    assertThat(owners.details(ownerId)).contains(owner.details());
    assertThat(pets.find(petId).orElseThrow().details()).isEqualTo(pet.details());
  }

  // tag::atomic-publication[]
  @Test
  void storesNeitherRegistrationWhenThePetNameViolatesTheSchema() {
    var factus = context.getBean(Factus.class);
    UUID ownerId = UUID.randomUUID();
    var owner = Owner.register(ownerId, LEE);
    var pet = new PetRegisteredV1(ownerId, UUID.randomUUID(), "  ", TODAY, dogTypeId);

    assertThatThrownBy(() -> factus.publish(List.of(owner, pet)))
        .isInstanceOf(FactValidationException.class)
        .hasMessageContaining("name");

    assertThat(events()).noneMatch(fact -> fact.aggIds().contains(ownerId));
  }

  // end::atomic-publication[]

  @Test
  void rejectsInvalidOwnerAndPetDetailsBeforePublishing() {
    UUID owner = commands.registerOwner(LEE);
    var valid = new PetDetails("Pip", TODAY, dogTypeId);
    UUID pet = commands.registerPet(owner, valid);
    int before = events().size();

    var missingCity = new OwnerDetails("Pat", "Lee", "1 Main St", "  ", "5551234567");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.registerOwner(missingCity))
        .withMessage("City is required");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.editOwner(owner, missingCity))
        .withMessage("City is required");
    var missingName = new PetDetails("\u2003", TODAY, dogTypeId);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.registerPet(owner, missingName))
        .withMessage("Pet name is required");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.editPet(owner, pet, missingName))
        .withMessage("Pet name is required");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.editPet(owner, pet, new PetDetails("Pip", TODAY, null)))
        .withMessage("Pet type is required");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.registerPet(owner, new PetDetails("Dot", null, dogTypeId)))
        .withMessage("Birth date is required");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.transferOwnership(pet, owner, owner))
        .withMessage("Choose a different owner");

    assertThat(events()).hasSize(before);
    assertThat(queries.findOwner(owner).orElseThrow().details()).isEqualTo(LEE);
    assertThat(queries.findPetForOwner(owner, pet).details()).isEqualTo(valid);
  }

  @Test
  void aggregateCommandsRejectUnknownAndDeletedRecordsWithoutPublishing() {
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Pip", TODAY, dogTypeId));
    commands.deleteOwner(owner);
    int before = events().size();

    for (UUID id : List.of(UUID.randomUUID(), owner)) {
      assertThatThrownBy(() -> commands.editOwner(id, LEE))
          .isInstanceOf(NoSuchElementException.class);
    }
    for (UUID id : List.of(UUID.randomUUID(), pet)) {
      assertThatThrownBy(() -> commands.recordPetDeath(id, TODAY))
          .isInstanceOf(NoSuchElementException.class);
      assertThatThrownBy(() -> commands.addVisit(owner, id, TODAY, "Exam"))
          .isInstanceOf(NoSuchElementException.class);
      assertThatThrownBy(() -> commands.deletePet(id)).isInstanceOf(NoSuchElementException.class);
    }
    assertThat(events()).hasSize(before);
  }

  @Test
  void ownerEditDoesNotRecreateAnOwnerDeletedDuringTheFirstAttempt() {
    UUID owner = commands.registerOwner(LEE);
    int before = events().size();
    var delayed =
        beforeFirstWrite(
            spy(context.getBean(Factus.class)),
            OwnerDetailsChangedV1.class,
            () -> commands.deleteOwner(owner));

    assertThatThrownBy(() -> delayed.editOwner(owner, LEE))
        .isInstanceOf(NoSuchElementException.class);
    assertThat(events()).hasSize(before + 1);
    assertThat(queries.findOwner(owner)).isEmpty();
  }

  @Test
  void ownerEditIgnoresABookingThatAlsoCarriesTheOwnerId() {
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Pip", TODAY, dogTypeId));
    var factus = spy(context.getBean(Factus.class));
    var delayed =
        beforeFirstWrite(
            factus,
            OwnerDetailsChangedV1.class,
            () -> commands.addVisit(owner, pet, TODAY.plusDays(1), "Exam"));

    var moved = new OwnerDetails("Pat", "Lee", "2 Oak St", "Monona", "5551234567");
    delayed.editOwner(owner, moved);

    // VisitBooked carries the owner ID, but Owner has no handler for it.
    verify(factus).toFact(any(OwnerDetailsChangedV1.class));
    assertThat(queries.ownerDetails(owner)).isEqualTo(moved);
  }

  @Test
  void deletingAPetIncludesAVisitBookedDuringTheFirstAttempt() {
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Pip", TODAY, dogTypeId));
    int before = events().size();
    var delayed =
        beforeFirstWrite(
            spy(context.getBean(Factus.class)),
            PetDeletedV1.class,
            () -> commands.addVisit(owner, pet, TODAY.plusDays(1), "Exam"));

    delayed.deletePet(pet);

    assertThat(events().stream().skip(before))
        .extracting(Fact::type)
        .containsExactly("VisitBooked", "VisitDeleted", "PetDeleted");
  }

  @Test
  void theLastOwnerEditWins() {
    UUID owner = commands.registerOwner(LEE);
    var moved = new OwnerDetails("Pat", "Lee", "2 Oak St", "Monona", "5551234567");
    var corrected = new OwnerDetails("Pat", "Lee", "1 Main St", "Madison", "5559876543");

    commands.editOwner(owner, moved);
    commands.editOwner(owner, corrected);

    assertThat(queries.ownerDetails(owner)).isEqualTo(corrected);
  }

  @Test
  void rejectsBlankCatalogNamesVetNamesAndVisitReasonsBeforePublishing() {
    UUID type = commands.addPetType("budgie");
    UUID specialty = commands.addSpecialty("avian care");
    UUID vet = commands.registerVet("Robin", "Grey");
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Sunny", TODAY, type));
    UUID visit = commands.addVisit(owner, pet, TODAY, "Checkup");
    int before = events().size();

    assertThatIllegalArgumentException().isThrownBy(() -> commands.addPetType(" "));
    assertThatIllegalArgumentException().isThrownBy(() -> commands.renamePetType(type, " "));
    assertThatIllegalArgumentException().isThrownBy(() -> commands.addSpecialty(" "));
    assertThatIllegalArgumentException().isThrownBy(() -> commands.renameSpecialty(specialty, " "));
    assertThatIllegalArgumentException().isThrownBy(() -> commands.registerVet(" ", "Grey"));
    assertThatIllegalArgumentException().isThrownBy(() -> commands.renameVet(vet, "Robin", " "));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.addVisit(owner, pet, TODAY, " "));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.changeVisitDescription(pet, visit, " "))
        .withMessage("A reason for the visit is required");
    assertThat(events()).hasSize(before);
    commands.deleteVet(vet);
  }

  @Test
  void petLookupForAnOwnerRequiresAMatchingOwnerId() {
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Pip", TODAY, dogTypeId));

    assertThat(queries.findPetForOwner(owner, pet)).isEqualTo(queries.findPet(pet));
    assertThatThrownBy(() -> queries.findPetForOwner(UUID.randomUUID(), pet))
        .isInstanceOf(NoSuchElementException.class);
    assertThatThrownBy(() -> queries.findPetForOwner(null, pet))
        .isInstanceOf(NoSuchElementException.class);
    assertThatThrownBy(() -> queries.findPet(UUID.randomUUID()))
        .isInstanceOf(NoSuchElementException.class);
  }

  @Test
  void petSnapshotsIncludeIndependentPublicationsAndCascadingDeletesOnTheNextRead() {
    var factus = context.getBean(Factus.class);
    UUID owner = commands.registerOwner(LEE);
    UUID pet = UUID.randomUUID();
    var before = factus.fetch(PetIndex.class);
    assertThat(before.find(pet)).isEmpty();

    factus.publish(new PetRegisteredV1(owner, pet, "Polly", TODAY, catTypeId));
    var registered = queries.findPetForOwner(owner, pet);
    assertThat(before.find(pet)).isEmpty();
    assertThat(registered.details().name()).isEqualTo("Polly");
    assertThat(registered.petTypeName()).isEqualTo("cat");
    assertThat(queries.findOwner(owner).orElseThrow().pets()).containsExactly(registered);

    context.getBean(SnapshotCache.class).remove(SnapshotIdentifier.of(PetIndex.class));
    assertThat(factus.fetch(PetIndex.class).find(pet)).contains(registered);
    commands.deleteOwner(owner);
    assertThat(factus.fetch(PetIndex.class).find(pet)).isEmpty();
  }

  @Test
  void oneTransferUpdatesBothOwnerAggregatesAndThePet() {
    var factus = context.getBean(Factus.class);
    UUID previousOwner = commands.registerOwner(LEE);
    UUID newOwner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(previousOwner, new PetDetails("Max", TODAY, dogTypeId));

    assertThat(factus.fetch(Owner.class, previousOwner).petIds()).containsExactly(pet);
    assertThat(factus.fetch(Owner.class, newOwner).petIds()).isEmpty();
    assertThat(factus.fetch(Pet.class, pet).ownerId()).isEqualTo(previousOwner);

    commands.transferOwnership(pet, previousOwner, newOwner);

    assertThat(factus.fetch(Owner.class, previousOwner).petIds()).isEmpty();
    assertThat(factus.fetch(Owner.class, newOwner).petIds()).containsExactly(pet);
    var transferred = factus.fetch(Pet.class, pet);
    assertThat(transferred.id()).isEqualTo(pet);
    assertThat(transferred.ownerId()).isEqualTo(newOwner);
    assertThat(factus.find(Owner.class, pet)).isEmpty();
  }

  @Test
  void keepsPetAndVisitHistoryAcrossOwnershipChanges() {
    UUID previous = commands.registerOwner(LEE);
    UUID current = commands.registerOwner(LEE);
    var updated = new OwnerDetails("Pat", "Grant", "2 Main St", "Madison", "5551234567");
    UUID pet =
        commands.registerPet(previous, new PetDetails("Max", TODAY.minusYears(2), dogTypeId));
    commands.editOwner(previous, updated);
    var dog = new PetDetails("Buddy", TODAY.minusYears(2), dogTypeId);
    commands.editPet(previous, pet, dog);
    UUID visit = commands.addVisit(previous, pet, TODAY.plusDays(2), "Checkup");
    commands.rescheduleVisit(pet, visit, TODAY.plusDays(3));
    var before = queries.findOwners("gra").getFirst();
    assertThat(before.details()).isEqualTo(updated);
    assertThat(before.pets()).extracting(PetView::petId).containsExactly(pet);

    commands.transferOwnership(pet, previous, current);
    assertThat(events().getLast().aggIds()).containsExactlyInAnyOrder(previous, current, pet);
    var laterCommands = commandsOn(TODAY.plusDays(5));
    assertThat(queries.findOwner(previous).orElseThrow().pets()).isEmpty();
    assertThat(queries.findOwner(current).orElseThrow().pets())
        .singleElement()
        .satisfies(
            transferred -> {
              assertThat(transferred.petId()).isEqualTo(pet);
              assertThat(transferred.ownerId()).isEqualTo(current);
              assertThat(transferred.details()).isEqualTo(dog);
            });
    var factus = context.getBean(Factus.class);
    assertThat(factus.find(Pet.class, previous)).isEmpty();
    assertThat(factus.find(Visit.class, pet)).isEmpty();
    assertThat(factus.find(Visit.class, previous)).isEmpty();
    assertThat(before.pets().getFirst().ownerId()).isEqualTo(previous);
    VisitView booking = queries.petHistory(pet).orElseThrow().visits().getFirst();
    assertThat(booking.scheduledDates()).containsExactly(TODAY.plusDays(2), TODAY.plusDays(3));
    var details = queries.findVisit(visit);
    assertThat(details.visit()).isEqualTo(booking);
    assertThat(details.pet().ownerId()).isEqualTo(current);
    assertThat(details.owner()).isEqualTo(LEE);
    assertThat(booking.statusOn(TODAY.plusDays(5))).isEqualTo(VisitView.Status.UNCONFIRMED);
    laterCommands.completeVisit(pet, visit, TODAY.plusDays(3));
    var completion = events().getLast();
    assertThat(completion.aggIds()).containsExactlyInAnyOrder(current, pet, visit);
    laterCommands.recordPetDeath(pet, TODAY.plusDays(4));

    // Pet and visit lookups do not need either aggregate.
    var snapshots = context.getBean(SnapshotCache.class);
    snapshots.remove(SnapshotIdentifier.of(Pet.class, pet));
    snapshots.remove(SnapshotIdentifier.of(Visit.class, visit));
    var history = queries.petHistory(pet).orElseThrow();
    assertThat(snapshots.find(SnapshotIdentifier.of(Pet.class, pet))).isEmpty();
    assertThat(snapshots.find(SnapshotIdentifier.of(Visit.class, visit))).isEmpty();
    assertThat(factus.fetch(Pet.class, pet).ownerId()).isEqualTo(current);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> laterCommands.cancelVisit(pet, visit))
        .withMessage("Visit is already closed");
    assertThat(history.pet().ownerId()).isEqualTo(current);
    assertThat(history.pet().visitIds()).containsExactly(visit);
    assertThat(history.visits().getFirst().scheduledDates()).isEqualTo(booking.scheduledDates());
    assertThat(history.pet().diedOn()).isEqualTo(TODAY.plusDays(4));
    assertThat(history.visits().getFirst().completedOn()).isEqualTo(TODAY.plusDays(3));
    assertThat(history.visits().getFirst().statusOn(TODAY.plusDays(5)))
        .isEqualTo(VisitView.Status.COMPLETED);
  }

  @Test
  void rechecksThePreviousOwnerWhenAnotherTransferCommitsFirst() {
    UUID original = commands.registerOwner(LEE);
    UUID current = commands.registerOwner(LEE);
    UUID intended = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(original, new PetDetails("Max", TODAY, dogTypeId));
    int before = events().size();
    var delayed =
        beforeFirstWrite(
            spy(context.getBean(Factus.class)),
            PetOwnershipTransferredV1.class,
            () -> commands.transferOwnership(pet, original, current));

    assertThatIllegalArgumentException()
        .isThrownBy(() -> delayed.transferOwnership(pet, original, intended))
        .withMessage("Ownership has changed since you opened this page.");
    assertThat(events()).hasSize(before + 1);
    assertThat(queries.findPet(pet).ownerId()).isEqualTo(current);
  }

  @Test
  void rejectsATransferWhenTheReceivingOwnerIsDeletedDuringTheAttempt() {
    UUID original = commands.registerOwner(LEE);
    UUID intended = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(original, new PetDetails("Max", TODAY, dogTypeId));
    int before = events().size();
    var delayed =
        beforeFirstWrite(
            spy(context.getBean(Factus.class)),
            PetOwnershipTransferredV1.class,
            () -> commands.deleteOwner(intended));

    assertThatThrownBy(() -> delayed.transferOwnership(pet, original, intended))
        .isInstanceOf(NoSuchElementException.class);
    assertThat(events()).hasSize(before + 1);
    assertThat(queries.findPet(pet).ownerId()).isEqualTo(original);
  }

  @Test
  void acceptsATransferWhenThePetHasReturnedToTheExpectedOwner() {
    UUID original = commands.registerOwner(LEE);
    UUID interim = commands.registerOwner(LEE);
    UUID intended = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(original, new PetDetails("Max", TODAY, dogTypeId));
    UUID previousOwner = queries.findPet(pet).ownerId();

    commands.transferOwnership(pet, original, interim);
    commands.transferOwnership(pet, interim, original);
    commands.transferOwnership(pet, previousOwner, intended);

    assertThat(queries.findPet(pet).ownerId()).isEqualTo(intended);
  }

  @Test
  void addingAVisitBooksItWithoutConfirmingAttendanceRegardlessOfDate() {
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Pip", TODAY.minusYears(1), dogTypeId));
    int before = events().size();

    for (var date : List.of(TODAY.minusDays(1), TODAY, TODAY.plusDays(1))) {
      commands.addVisit(owner, pet, date, "Exam");
    }

    assertThat(events().stream().skip(before))
        .extracting(Fact::type)
        .containsExactly("VisitBooked", "VisitBooked", "VisitBooked");
    assertThat(queries.petHistory(pet).orElseThrow().visits())
        .extracting(visit -> visit.statusOn(TODAY))
        .containsExactly(
            VisitView.Status.UNCONFIRMED, VisitView.Status.SCHEDULED, VisitView.Status.SCHEDULED);
  }

  @Test
  void visitRegistrationRechecksTheExpectedOwnerWhenATransferCommitsFirst() {
    UUID original = commands.registerOwner(LEE);
    UUID current = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(original, new PetDetails("Milo", TODAY, catTypeId));
    int before = events().size();
    var delayed =
        beforeFirstWrite(
            spy(context.getBean(Factus.class)),
            VisitBookedV1.class,
            () -> commands.transferOwnership(pet, original, current));

    assertThatIllegalArgumentException()
        .isThrownBy(() -> delayed.addVisit(original, pet, TODAY.plusDays(1), "Checkup"))
        .withMessage("Ownership has changed since you opened this page.");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.addVisit(original, pet, TODAY, "Exam"))
        .withMessage("Ownership has changed since you opened this page.");
    assertThat(events()).hasSize(before + 1);
    assertThat(queries.findPetForOwner(current, pet).visitIds()).isEmpty();
  }

  @Test
  void rechecksDeathDateWhenAVisitIsCompletedDuringTheFirstAttempt() {
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Lily", TODAY.minusYears(1), catTypeId));
    UUID visit = commands.addVisit(owner, pet, TODAY, "Checkup");
    int before = events().size();
    var delayed =
        beforeFirstWrite(
            spy(context.getBean(Factus.class)),
            PetDeceasedV1.class,
            () -> commands.completeVisit(pet, visit, TODAY));

    assertThatIllegalArgumentException()
        .isThrownBy(() -> delayed.recordPetDeath(pet, TODAY.minusDays(1)))
        .withMessageContaining("completed visit");
    var after = events();
    assertThat(after).hasSize(before + 1);
    assertThat(after.getLast().type()).isEqualTo("VisitCompleted");
    var unchanged = queries.findPetForOwner(owner, pet);
    assertThat(unchanged.visitIds()).containsExactly(visit);
    assertThat(unchanged.deceased()).isFalse();
  }

  @Test
  void petDatesMustIncludeEveryCompletedVisit() {
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Ivy", TODAY.minusYears(1), catTypeId));
    LocalDate first = TODAY.minusDays(8);
    LocalDate last = TODAY.minusDays(2);
    // The actual attendance dates determine the bounds, even if the bookings were different.
    commands.completeVisit(pet, commands.addVisit(owner, pet, first.plusDays(1), "Checkup"), first);
    commands.completeVisit(
        pet, commands.addVisit(owner, pet, last.minusDays(1), "Follow-up"), last);
    int count = events().size();

    var lateBirth = new PetDetails("Ivy", first.plusDays(1), catTypeId);
    assertThatIllegalArgumentException().isThrownBy(() -> commands.editPet(owner, pet, lateBirth));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.recordPetDeath(pet, last.minusDays(1)));
    assertThat(events()).hasSize(count);

    commands.editPet(owner, pet, new PetDetails("Ivy", first, catTypeId));
    commands.recordPetDeath(pet, last);
    var updated = queries.findPetForOwner(owner, pet);
    assertThat(updated.details().birthDate()).isEqualTo(first);
    assertThat(updated.diedOn()).isEqualTo(last);
  }

  @Test
  void attendanceMustFallWithinTheRecordedLifetimeIncludingBothEndpoints() {
    UUID owner = commands.registerOwner(LEE);
    LocalDate birth = TODAY.minusDays(30);
    LocalDate death = TODAY.minusDays(1);
    UUID pet = commands.registerPet(owner, new PetDetails("Pip", birth, catTypeId));
    UUID first = commands.addVisit(owner, pet, birth, "First exam");
    UUID last = commands.addVisit(owner, pet, death, "Emergency");
    commands.recordPetDeath(pet, death);
    int count = events().size();

    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.completeVisit(pet, first, birth.minusDays(1)));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.completeVisit(pet, last, death.plusDays(1)));
    assertThat(events()).hasSize(count);

    commands.completeVisit(pet, first, birth);
    commands.completeVisit(pet, last, death);
    assertThat(queries.findVisit(first).visit().completedOn()).isEqualTo(birth);
    assertThat(queries.findVisit(last).visit().completedOn()).isEqualTo(death);
  }

  @Test
  void deletingACompletedVisitOnlyRemovesItsOwnConstraint() {
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Dot", TODAY.minusYears(1), catTypeId));
    LocalDate retained = TODAY.minusDays(3);
    commands.completeVisit(pet, commands.addVisit(owner, pet, retained, "Checkup"), retained);
    UUID deleted = commands.addVisit(owner, pet, TODAY, "Duplicate entry");
    commands.completeVisit(pet, deleted, TODAY);
    commands.deleteVisit(pet, deleted);
    int count = events().size();

    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.recordPetDeath(pet, retained.minusDays(1)));
    assertThat(events()).hasSize(count);
    commands.recordPetDeath(pet, retained);
    assertThat(queries.findPetForOwner(owner, pet).diedOn()).isEqualTo(retained);
  }

  @Test
  void retriesWithFreshPetNamesWhenAnotherRegistrationCommitsFirst() {
    UUID owner = commands.registerOwner(LEE);
    var pet = new PetDetails("Pip", TODAY, dogTypeId);
    var delayed =
        beforeFirstWrite(
            spy(context.getBean(Factus.class)),
            PetRegisteredV1.class,
            () -> commands.registerPet(owner, pet));

    assertThatIllegalArgumentException()
        .isThrownBy(() -> delayed.registerPet(owner, pet))
        .withMessage("Owner already has a pet with that name");
    assertThat(queries.findOwner(owner).orElseThrow().pets())
        .extracting(PetView::details)
        .containsExactly(pet);
  }

  @Test
  void checksPetNamesWithinEachOwnerAndRejectsInvalidChangesWithoutPublication() {
    UUID first = commands.registerOwner(LEE);
    UUID second = commands.registerOwner(LEE);
    var max = new PetDetails("Max", TODAY, catTypeId);
    UUID pet = commands.registerPet(first, max);
    commands.registerPet(second, max);
    UUID other = commands.registerPet(first, new PetDetails("Luna", TODAY, catTypeId));
    int count = events().size();

    assertThatIllegalArgumentException().isThrownBy(() -> commands.registerPet(first, max));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.registerPet(first, new PetDetails(" mAX ", TODAY, catTypeId)))
        .withMessage("Owner already has a pet with that name");
    assertThatIllegalArgumentException().isThrownBy(() -> commands.editPet(first, other, max));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.editPet(second, other, new PetDetails("Nova", TODAY, catTypeId)))
        .withMessage("Ownership has changed since you opened this page.");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.transferOwnership(pet, first, second))
        .withMessage("Owner already has a pet with that name");
    assertThatIllegalArgumentException()
        .isThrownBy(
            () ->
                commands.registerPet(first, new PetDetails("Milo", TODAY.plusDays(1), catTypeId)));
    assertThatIllegalArgumentException()
        .isThrownBy(
            () -> commands.registerPet(first, new PetDetails("Milo", TODAY, UUID.randomUUID())));
    assertThat(queries.findOwner(first).orElseThrow().pets())
        .extracting(PetView::petId)
        .containsExactly(other, pet);
    assertThat(events()).hasSize(count);
  }

  @Test
  void visitChangesRejectAnotherPetOfTheSameOwnerWithoutPublishing() {
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Pip", TODAY, dogTypeId));
    UUID other = commands.registerPet(owner, new PetDetails("Dot", TODAY, dogTypeId));
    UUID visit = commands.addVisit(owner, pet, TODAY.plusDays(1), "Exam");
    int before = events().size();

    assertThatThrownBy(() -> commands.changeVisitDescription(other, visit, "Checkup"))
        .isInstanceOf(NoSuchElementException.class);
    assertThatThrownBy(() -> commands.rescheduleVisit(other, visit, TODAY.plusDays(2)))
        .isInstanceOf(NoSuchElementException.class);
    assertThatThrownBy(() -> commands.cancelVisit(other, visit))
        .isInstanceOf(NoSuchElementException.class);
    assertThatThrownBy(() -> commands.completeVisit(other, visit, TODAY))
        .isInstanceOf(NoSuchElementException.class);
    assertThatThrownBy(() -> commands.deleteVisit(other, visit))
        .isInstanceOf(NoSuchElementException.class);
    assertThat(events()).hasSize(before);
  }

  @Test
  void reschedulingLoadsEachAggregateOnce() {
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Olive", TODAY, catTypeId));
    UUID visit = commands.addVisit(owner, pet, TODAY.plusDays(1), "Exam");
    var factus = spy(context.getBean(Factus.class));

    commandsWith(factus, TODAY).rescheduleVisit(pet, visit, TODAY.plusDays(2));

    verify(factus).find(Visit.class, visit);
    verify(factus).find(Pet.class, pet);
    assertThat(queries.findVisit(visit).visit().visitDate()).isEqualTo(TODAY.plusDays(2));
  }

  @Test
  void descriptionCorrectionsAndReschedulingAreIndependent() {
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Pearl", TODAY, catTypeId));
    LocalDate booked = TODAY.plusDays(1);
    LocalDate rescheduled = TODAY.plusDays(3);
    UUID visit = commands.addVisit(owner, pet, booked, "Checkup");

    commands.rescheduleVisit(pet, visit, rescheduled);
    commands.changeVisitDescription(pet, visit, "Follow-up");

    var view = queries.findVisit(visit).visit();
    assertThat(view.scheduledDates()).containsExactly(booked, rescheduled);
    assertThat(view.description()).isEqualTo("Follow-up");
    assertThat(view.statusOn(rescheduled)).isEqualTo(VisitView.Status.SCHEDULED);
    assertThat(view.statusOn(rescheduled.plusDays(1))).isEqualTo(VisitView.Status.UNCONFIRMED);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.rescheduleVisit(pet, visit, rescheduled))
        .withMessage("Visit date is unchanged");

    commands.rescheduleVisit(pet, visit, booked);
    assertThat(queries.findVisit(visit).visit().description()).isEqualTo("Follow-up");
  }

  @Test
  void reschedulingUsesTheLatestAppointmentOnRetry() {
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Sky", TODAY, dogTypeId));
    UUID visit = commands.addVisit(owner, pet, TODAY.plusDays(1), "Exam");
    var factus = spy(context.getBean(Factus.class));
    var delayed =
        beforeFirstWrite(
            factus,
            VisitRescheduledV1.class,
            () -> commands.rescheduleVisit(pet, visit, TODAY.plusDays(2)));

    delayed.rescheduleVisit(pet, visit, TODAY.plusDays(3));

    var attempts = ArgumentCaptor.forClass(VisitRescheduledV1.class);
    verify(factus, times(2)).toFact(attempts.capture());
    assertThat(attempts.getValue().previousVisitDate()).isEqualTo(TODAY.plusDays(2));
    assertThat(queries.findVisit(visit).visit().scheduledDates())
        .containsExactly(TODAY.plusDays(1), TODAY.plusDays(2), TODAY.plusDays(3));
  }

  @Test
  void cancelledVisitsAllowDescriptionCorrectionsButNoScheduleChanges() {
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Pip", TODAY, dogTypeId));
    UUID visit = commands.addVisit(owner, pet, TODAY.plusDays(1), "Checkup");
    commands.cancelVisit(pet, visit);
    var cancelled = queries.petHistory(pet).orElseThrow().visits().getFirst();
    assertThat(cancelled.cancelledOn()).isEqualTo(TODAY);
    assertThat(cancelled.statusOn(TODAY)).isEqualTo(VisitView.Status.CANCELLED);
    commands.changeVisitDescription(pet, visit, "Vaccination");
    assertThat(queries.findVisit(visit).visit().description()).isEqualTo("Vaccination");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.rescheduleVisit(pet, visit, TODAY.plusDays(2)))
        .withMessage("Visit is already closed");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.completeVisit(pet, visit, TODAY))
        .withMessage("Visit is already closed");
    commands.recordPetDeath(pet, TODAY);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.addVisit(owner, pet, TODAY.plusDays(1), "Checkup"));
  }

  @Test
  void visitIndexFollowsTheSubscriptionWithoutExplicitUpdates() {
    var visitIndex = context.getBean(VisitIndex.class);
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Kiwi", TODAY, catTypeId));
    UUID first = commands.addVisit(owner, pet, TODAY.plusDays(2), "Exam");
    UUID second = commands.addVisit(owner, pet, TODAY.plusDays(1), "Checkup");
    commands.rescheduleVisit(pet, first, TODAY.plusDays(3));
    commands.cancelVisit(pet, first);
    context
        .getBean(Factus.class)
        .publish(new VisitDescriptionChangedV1(owner, pet, second, "Vaccination"));
    commands.completeVisit(pet, second, TODAY);

    var cancelled = queries.findVisit(first).visit();
    var completed = queries.findVisit(second).visit();
    assertThat(cancelled.scheduledDates()).containsExactly(TODAY.plusDays(2), TODAY.plusDays(3));
    assertThat(cancelled.cancelledOn()).isEqualTo(TODAY);
    assertThat(completed.description()).isEqualTo("Vaccination");
    assertThat(completed.completedOn()).isEqualTo(TODAY);
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () ->
                assertThat(visitIndex.visits())
                    .filteredOn(visit -> pet.equals(visit.petId()))
                    .containsExactly(completed, cancelled));

    commands.deleteVisit(pet, first);
    assertThatThrownBy(() -> queries.findVisit(first)).isInstanceOf(NoSuchElementException.class);
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () ->
                assertThat(visitIndex.visits())
                    .filteredOn(visit -> pet.equals(visit.petId()))
                    .containsExactly(completed));
  }

  @Test
  void summariesExcludeDeletedVisitsAndPetsWhoseOwnerDisappearedBetweenReads() {
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Clover", TODAY, dogTypeId));
    UUID first = commands.addVisit(owner, pet, TODAY.plusDays(1), "Exam");
    UUID second = commands.addVisit(owner, pet, TODAY.plusDays(2), "Follow-up");
    var remaining = queries.findVisit(second).visit();

    // Hold the subscription at the point before the first visit was deleted.
    var visits = mock(VisitIndex.class);
    when(visits.visits()).thenReturn(List.of(queries.findVisit(first).visit(), remaining));
    commands.deleteVisit(pet, first);
    var projections = spy(context.getBean(Factus.class));
    var reads = queriesWith(projections, visits);
    var current = queries.findPetForOwner(owner, pet);
    assertThat(reads.listPetSummaries()).contains(new PetSummary(current, LEE));
    assertThat(reads.listVisitSummaries())
        .containsExactly(new VisitSummary(remaining, current, LEE));

    // The pet snapshot still includes Clover when the newer owner snapshot omits Lee.
    var pets = projections.fetch(PetIndex.class);
    doReturn(pets).when(projections).fetch(PetIndex.class);
    commands.deleteOwner(owner);
    assertThat(reads.listPetSummaries()).extracting(PetSummary::pet).doesNotContain(current);
    assertThat(reads.listVisitSummaries()).isEmpty();
  }

  @Test
  void visitDetailsLoadOnlyTheRequestedVisitEvenWhenThePetHasOtherBookings() {
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Ginger", TODAY, catTypeId));
    UUID visit = commands.addVisit(owner, pet, TODAY.plusDays(1), "Exam");
    commands.addVisit(owner, pet, TODAY.plusDays(2), "Follow-up");
    var projections = spy(context.getBean(Factus.class));

    var visitIndex = mock(VisitIndex.class);
    var details = queriesWith(projections, visitIndex).findVisit(visit);

    var history = ArgumentCaptor.forClass(VisitHistory.class);
    verify(projections).update(history.capture());
    verifyNoInteractions(visitIndex);
    assertThat(details.visit().visitId()).isEqualTo(visit);
    assertThat(history.getValue().visits()).containsExactly(details.visit());
  }

  @Test
  void loadsOnlyTheCurrentOwnersPetsInOneUpdateIncludingVisitsBeforeATransfer() {
    UUID owner = commands.registerOwner(LEE);
    UUID previous = commands.registerOwner(LEE);
    UUID first = commands.registerPet(previous, new PetDetails("Milo", TODAY, catTypeId));
    UUID sibling = commands.registerPet(previous, new PetDetails("Nina", TODAY, catTypeId));
    UUID second = commands.registerPet(owner, new PetDetails("Pip", TODAY, catTypeId));
    UUID third = commands.registerPet(owner, new PetDetails("Ziggy", TODAY, catTypeId));
    UUID earlier = commands.addVisit(previous, first, TODAY.plusDays(1), "Exam");
    commands.addVisit(previous, sibling, TODAY.plusDays(2), "Unrelated");
    commands.transferOwnership(first, previous, owner);
    UUID later = commands.addVisit(owner, second, TODAY.plusDays(3), "Follow-up");
    var pets = queries.findOwner(owner).orElseThrow().pets().reversed();
    var projections = spy(context.getBean(Factus.class));
    var reads = queriesWith(projections);

    assertThat(reads.petHistories(List.of())).isEmpty();
    verifyNoInteractions(projections);
    var histories = reads.petHistories(pets);

    var history = ArgumentCaptor.forClass(VisitHistory.class);
    verify(projections).update(history.capture());
    assertThat(history.getValue().visits())
        .extracting(VisitView::visitId)
        .containsExactly(earlier, later);
    assertThat(histories).extracting(PetHistory::pet).containsExactlyElementsOf(pets);
    assertThat(histories.getFirst().pet().petId()).isEqualTo(third);
    assertThat(histories.getFirst().visits()).isEmpty();
    assertThat(histories.get(1).visits()).extracting(VisitView::visitId).containsExactly(later);
    assertThat(histories.getLast().visits())
        .extracting(VisitView::visitId)
        .containsExactly(earlier);
  }

  @Test
  void ownerSearchOrdersMatchesBySurnameThenFirstNameAndIncludesOwnersWithoutPets() {
    UUID alex =
        commands.registerOwner(new OwnerDetails("Alex", "Stowe", "1 Oak St", "York", "5551111111"));
    UUID zoe =
        commands.registerOwner(new OwnerDetails("Zoe", "Stone", "2 Oak St", "York", "5552222222"));
    UUID ava =
        commands.registerOwner(new OwnerDetails("Ava", "Stone", "3 Oak St", "York", "5553333333"));
    commands.registerOwner(LEE);
    UUID pip = commands.registerPet(alex, new PetDetails("Pip", TODAY, catTypeId));
    UUID dot = commands.registerPet(ava, new PetDetails("Dot", TODAY, catTypeId));

    var matches = queries.findOwners(" sTo ");

    assertThat(matches).extracting(OwnerView::ownerId).containsExactly(ava, zoe, alex);
    assertThat(matches.getFirst().pets()).extracting(PetView::petId).containsExactly(dot);
    assertThat(matches.get(1).pets()).isEmpty();
    assertThat(matches.getLast().pets()).extracting(PetView::petId).containsExactly(pip);
    for (var match : matches) {
      assertThat(queries.findOwner(match.ownerId())).contains(match);
    }
  }

  @Test
  void scopesVisitHistoryToOnePetAndKeepsOwnerLookupsIndependentOfAggregates() {
    UUID owner = commands.registerOwner(LEE);
    UUID first = commands.registerPet(owner, new PetDetails("Pip", TODAY, dogTypeId));
    UUID second = commands.registerPet(owner, new PetDetails("Dot", TODAY, dogTypeId));
    UUID visit = commands.addVisit(owner, first, TODAY.plusDays(2), "Checkup");
    commands.addVisit(owner, second, TODAY.plusDays(1), "Follow-up");
    var snapshots = context.getBean(SnapshotCache.class);
    snapshots.remove(SnapshotIdentifier.of(Owner.class, owner));
    snapshots.remove(SnapshotIdentifier.of(Pet.class, first));
    snapshots.remove(SnapshotIdentifier.of(Pet.class, second));

    var ownerView = queries.findOwner(owner).orElseThrow();
    assertThat(ownerView.pets()).extracting(PetView::petId).containsExactly(second, first);
    assertThat(queries.findOwners("lee")).contains(ownerView);
    assertThat(queries.petHistory(first).orElseThrow().visits())
        .extracting(VisitView::visitId)
        .containsExactly(visit);
    assertThat(snapshots.find(SnapshotIdentifier.of(Owner.class, owner))).isEmpty();
    assertThat(snapshots.find(SnapshotIdentifier.of(Pet.class, first))).isEmpty();
    assertThat(snapshots.find(SnapshotIdentifier.of(Pet.class, second))).isEmpty();
  }

  @Test
  void petTypeNamesIgnoreCaseForUniquenessAndKeepTheChosenCapitalization() {
    var factus = context.getBean(Factus.class);
    UUID type = commands.addPetType("  Grey Parrot\u2003");
    UUID other = commands.addPetType("Macaw");
    assertThat(factus.find(PetType.class, type).orElseThrow().name()).isEqualTo("Grey Parrot");

    commands.renamePetType(type, " Grey parrot ");
    assertThat(factus.find(PetType.class, type).orElseThrow().name()).isEqualTo("Grey parrot");

    int before = events().size();
    commands.renamePetType(type, " Grey parrot ");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.addPetType(" GREY PARROT "))
        .withMessage("Pet type already exists");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.renamePetType(other, "Grey Parrot"))
        .withMessage("Pet type already exists");
    assertThat(events()).hasSize(before);
  }

  @Test
  void renamingOneTypeUpdatesEveryPetViewWithASingleCatalogEvent() {
    UUID type = commands.addPetType("pony");
    UUID owner = commands.registerOwner(LEE);
    UUID first = commands.registerPet(owner, new PetDetails("Ginger", TODAY, type));
    UUID second = commands.registerPet(owner, new PetDetails("Pepper", TODAY, type));
    var original = queries.findPetForOwner(owner, first);
    int before = events().size();

    commands.renamePetType(type, "horse");

    var after = events();
    assertThat(after).hasSize(before + 1);
    assertThat(after.getLast().type()).isEqualTo("PetTypeRenamed");
    assertThat(after.getLast().aggIds()).containsExactly(type);
    assertThat(original.petTypeName()).isEqualTo("pony");
    assertThat(queries.findOwner(owner).orElseThrow().pets())
        .extracting(PetView::petTypeName)
        .containsExactly("horse", "horse");
    assertThat(queries.findPetForOwner(owner, first).details()).isEqualTo(original.details());
    assertThat(queries.findPetForOwner(owner, second).details().petTypeId()).isEqualTo(type);
  }

  @Test
  void changingAPetsTypeReleasesOnlyThePreviousTypeForDeletion() {
    UUID original = commands.addPetType("lizard");
    UUID replacement = commands.addPetType("iguana");
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Spike", TODAY, original));

    commands.editPet(owner, pet, new PetDetails("Spike", TODAY, replacement));
    commands.deletePetType(original);

    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.deletePetType(replacement))
        .withMessage("Pet type is in use");
    assertThat(queries.findPetForOwner(owner, pet).petTypeName()).isEqualTo("iguana");
  }

  @Test
  void registrationRechecksTheTypeWhenDeletionCommitsFirst() {
    UUID type = commands.addPetType("goldfish");
    UUID owner = commands.registerOwner(LEE);
    var delayed =
        beforeFirstWrite(
            spy(context.getBean(Factus.class)),
            PetRegisteredV1.class,
            () -> commands.deletePetType(type));

    assertThatIllegalArgumentException()
        .isThrownBy(() -> delayed.registerPet(owner, new PetDetails("Finn", TODAY, type)))
        .withMessageContaining("Unknown pet type");
    assertThat(queries.findOwner(owner).orElseThrow().pets()).isEmpty();
  }

  @Test
  void deletionRechecksUsageWhenRegistrationCommitsFirst() {
    UUID type = commands.addPetType("guinea pig");
    UUID owner = commands.registerOwner(LEE);
    var delayed =
        beforeFirstWrite(
            spy(context.getBean(Factus.class)),
            PetTypeDeletedV1.class,
            () -> commands.registerPet(owner, new PetDetails("Poppy", TODAY, type)));

    assertThatIllegalArgumentException()
        .isThrownBy(() -> delayed.deletePetType(type))
        .withMessage("Pet type is in use");
    assertThat(queries.findOwner(owner).orElseThrow().pets())
        .extracting(PetView::petTypeName)
        .containsExactly("guinea pig");
  }

  @Test
  void renamingATypeIgnoresUnrelatedOwnerRegistrations() {
    UUID type = commands.addPetType("snake");
    var factus = spy(context.getBean(Factus.class));
    var delayed =
        beforeFirstWrite(factus, PetTypeRenamedV1.class, () -> commands.registerOwner(LEE));

    delayed.renamePetType(type, "python");

    verify(factus).toFact(any(PetTypeRenamedV1.class));
  }

  @Test
  void scheduledRefreshPicksUpIndependentPetTypeChangesWithoutAQuery() {
    var catalog = context.getBean(PetTypeCatalog.class);
    var before = queries.petTypes();
    var id = UUID.randomUUID();
    context.getBean(Factus.class).publish(new PetTypeAddedV1(id, "ferret"));

    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(() -> assertThat(catalog.all()).containsEntry(id, "ferret"));
    assertThat(before).doesNotContainKey(id);
    assertThat(queries.petTypes()).containsEntry(id, "ferret");
    commands.deletePetType(id);
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(() -> assertThat(catalog.all()).doesNotContainKey(id));
  }

  @Test
  void readsIndependentVetChangesOnDemand() {
    var factus = context.getBean(Factus.class);
    var id = UUID.randomUUID();
    factus.publish(new VetRegisteredV1(id, "Robin", "Stone"));

    assertThat(queries.findVet(id)).isEqualTo(new VetView(id, "Robin", "Stone", List.of()));
    factus.publish(new VetDeletedV1(id));
    assertThat(queries.listVets()).extracting(VetView::vetId).doesNotContain(id);
  }

  @Test
  void loadsVetAndAvailableSpecialtiesInOneDirectoryUpdate() {
    UUID orthopedics = commands.addSpecialty("orthopedics");
    UUID anesthesia = commands.addSpecialty("anesthesia");
    UUID pathology = commands.addSpecialty("pathology");
    UUID vet = commands.registerVet("Dana", "Lee", Set.of(pathology));
    var projections = spy(context.getBean(Factus.class));

    var details = queriesWith(projections).vetDetails(vet);

    verify(projections).update(same(context.getBean(VetIndex.class)));
    // A later directory update must leave both parts of the earlier result intact.
    commands.assignSpecialtyToVet(vet, anesthesia);
    var updated = queries.vetDetails(vet);
    assertThat(updated.vet().specialtyIds()).containsExactlyInAnyOrder(pathology, anesthesia);
    assertThat(updated.availableSpecialties())
        .extracting(SpecialtyView::specialtyId)
        .doesNotContain(anesthesia, pathology);

    assertThat(details.vet().vetId()).isEqualTo(vet);
    assertThat(details.vet().specialtyIds()).containsExactly(pathology);
    assertThat(details.availableSpecialties()).extracting(SpecialtyView::name).isSorted();
    assertThat(details.availableSpecialties())
        .extracting(SpecialtyView::specialtyId)
        .containsSubsequence(anesthesia, orthopedics)
        .doesNotContain(pathology);
    commands.deleteVet(vet);
    commands.deleteSpecialty(pathology);
    commands.deleteSpecialty(anesthesia);
    commands.deleteSpecialty(orthopedics);
  }

  @Test
  void specialtyNamesIgnoreCaseForUniquenessAndKeepTheChosenCapitalization() {
    UUID specialty = commands.addSpecialty("  Emergency Care\u2003");
    UUID other = commands.addSpecialty("Rehabilitation");
    assertThat(queries.specialties()).containsEntry(specialty, "Emergency Care");

    commands.renameSpecialty(specialty, " Emergency care ");
    assertThat(queries.specialties()).containsEntry(specialty, "Emergency care");

    int before = events().size();
    commands.renameSpecialty(specialty, " Emergency care ");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.addSpecialty(" EMERGENCY CARE "))
        .withMessage("Specialty already exists");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.renameSpecialty(other, "Emergency Care"))
        .withMessage("Specialty already exists");
    assertThat(events()).hasSize(before);
  }

  @Test
  void readsUnassignedSpecialtiesOnDemandAndReservesTheirNames() {
    var factus = context.getBean(Factus.class);
    UUID id = UUID.randomUUID();
    var addition = factus.publish(new SpecialtyAddedV1(id, " oncology "), Fact::id);
    var before = queries.specialties();
    assertThat(before).containsEntry(id, " oncology ");
    assertThat(context.getBean(VetIndex.class).factStreamPosition().factId()).isEqualTo(addition);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.addSpecialty("Oncology"))
        .withMessage("Specialty already exists");

    commands.renameSpecialty(id, "medical oncology");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.addSpecialty("medical oncology"))
        .withMessage("Specialty already exists");
    assertThat(queries.specialties()).containsEntry(id, "medical oncology");
    assertThat(before).containsEntry(id, " oncology ");

    commands.deleteSpecialty(id);
    assertThat(queries.specialties()).doesNotContainKey(id);
  }

  @Test
  void checksInitialAndLaterAssignmentsWithoutLoadingSpecialtyAggregates() {
    UUID initial = commands.addSpecialty("anatomy");
    UUID later = commands.addSpecialty("toxicology");
    var factus = spy(context.getBean(Factus.class));
    var clinic = commandsWith(factus, TODAY);

    UUID vet = clinic.registerVet("Jo", "Marsh", Set.of(initial));
    clinic.assignSpecialtyToVet(vet, later);

    verify(factus).find(Vet.class, vet);
    verify(factus, never()).find(eq(Specialty.class), any(UUID.class));
    assertThat(queries.findVet(vet).specialtyIds()).containsExactlyInAnyOrder(initial, later);
    commands.deleteVet(vet);
  }

  @Test
  void vetRegistrationPublishesTheVetAndBothInitialAssignmentsTogether() {
    UUID nephrology = commands.addSpecialty("nephrology");
    UUID urology = commands.addSpecialty("urology");
    int before = events().size();

    UUID vet = commands.registerVet("Dana", "King", Set.of(nephrology, urology));

    try {
      var published = events().stream().skip(before).toList();
      assertThat(published)
          .extracting(Fact::type)
          .containsExactly("VetRegistered", "SpecialtyAssignedToVet", "SpecialtyAssignedToVet");
      assertThat(published.getFirst().aggIds()).containsExactly(vet);
      assertThat(published.stream().skip(1))
          .extracting(Fact::aggIds)
          .containsExactlyInAnyOrder(Set.of(vet, nephrology), Set.of(vet, urology));
    } finally {
      commands.deleteVet(vet);
      commands.deleteSpecialty(nephrology);
      commands.deleteSpecialty(urology);
    }
  }

  @Test
  void vetRegistrationPublishesNothingWhenAnInitialSpecialtyIsDeletedFirst() {
    UUID specialty = commands.addSpecialty("ophthalmology");
    int before = events().size();
    var delayed =
        beforeFirstWrite(
            spy(context.getBean(Factus.class)),
            SpecialtyAssignedToVetV1.class,
            () -> commands.deleteSpecialty(specialty));

    assertThatIllegalArgumentException()
        .isThrownBy(() -> delayed.registerVet("Dana", "King", Set.of(specialty)))
        .withMessage("This specialty is no longer available.");
    var after = events();
    assertThat(after).hasSize(before + 1);
    assertThat(after.getLast().type()).isEqualTo("SpecialtyDeleted");
  }

  @Test
  void assignmentRechecksTheSpecialtyWhenDeletionCommitsFirst() {
    UUID specialty = commands.addSpecialty("endocrinology");
    UUID vet = commands.registerVet("Sam", "Blake");
    var delayed =
        beforeFirstWrite(
            spy(context.getBean(Factus.class)),
            SpecialtyAssignedToVetV1.class,
            () -> commands.deleteSpecialty(specialty));

    assertThatIllegalArgumentException()
        .isThrownBy(() -> delayed.assignSpecialtyToVet(vet, specialty))
        .withMessage("This specialty is no longer available.");
    assertThat(queries.findVet(vet).specialtyIds()).isEmpty();
    commands.deleteVet(vet);
  }

  @Test
  void specialtyDeletionRechecksAssignmentsWhenAnAssignmentCommitsFirst() {
    UUID specialty = commands.addSpecialty("neurology");
    UUID vet = commands.registerVet("Drew", "Brooks");
    var delayed =
        beforeFirstWrite(
            spy(context.getBean(Factus.class)),
            SpecialtyDeletedV1.class,
            () -> commands.assignSpecialtyToVet(vet, specialty));

    assertThatIllegalArgumentException()
        .isThrownBy(() -> delayed.deleteSpecialty(specialty))
        .withMessage("Specialty is in use");
    assertThat(queries.specialties()).containsEntry(specialty, "neurology");
    assertThat(queries.findVet(vet).specialtyIds()).containsExactly(specialty);
    commands.deleteVet(vet);
  }

  @Test
  void vetLockAttemptCatchesUpBeforeCheckingAssignments() {
    UUID specialty = commands.addSpecialty("cardiology");
    UUID vet = commands.registerVet("Jordan", "Wells");
    var factus = context.getBean(Factus.class);
    var assignment = factus.publish(new SpecialtyAssignedToVetV1(vet, specialty), Fact::id);

    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.assignSpecialtyToVet(vet, specialty))
        .withMessage("Specialty already assigned");
    // No directory query or successful write has advanced the index since the external change.
    assertThat(context.getBean(VetIndex.class).factStreamPosition().factId()).isEqualTo(assignment);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.deleteSpecialty(specialty))
        .withMessage("Specialty is in use");

    commands.deleteVet(vet);
    commands.deleteSpecialty(specialty);
  }

  @Test
  void renamingAVetPreservesASpecialtyAssignedDuringTheFirstAttempt() {
    UUID specialty = commands.addSpecialty("dermatology");
    UUID vet = commands.registerVet("Jules", "Reid");
    var delayed =
        beforeFirstWrite(
            spy(context.getBean(Factus.class)),
            VetRenamedV1.class,
            () -> commands.assignSpecialtyToVet(vet, specialty));

    delayed.renameVet(vet, "Julia", "Reed");

    assertThat(queries.findVet(vet))
        .isEqualTo(
            new VetView(
                vet, "Julia", "Reed", List.of(new SpecialtyView(specialty, "dermatology"))));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.assignSpecialtyToVet(vet, specialty))
        .withMessage("Specialty already assigned");
    commands.deleteVet(vet);
  }

  @Test
  void keepsSpecialtyIdsWhenARenameChangesTheDisplayOrder() {
    UUID radiology = commands.addSpecialty("radiology");
    UUID optometry = commands.addSpecialty("optometry");
    UUID vet = commands.registerVet("Dana", "Park", Set.of(radiology));
    commands.assignSpecialtyToVet(vet, optometry);
    var before = queries.findVet(vet);

    commands.renameSpecialty(radiology, "diagnostic imaging");

    var imaging = new SpecialtyView(radiology, "diagnostic imaging");
    var eyeCare = new SpecialtyView(optometry, "optometry");
    var renamed = queries.findVet(vet);
    assertThat(renamed.specialties()).containsExactly(imaging, eyeCare);
    assertThat(renamed.specialtyIds()).containsExactlyInAnyOrder(radiology, optometry);
    assertThat(before.specialties())
        .containsExactly(eyeCare, new SpecialtyView(radiology, "radiology"));

    commands.removeSpecialtyFromVet(vet, optometry);
    assertThat(queries.findVet(vet).specialties()).containsExactly(imaging);
    commands.deleteVet(vet);
  }

  @Test
  void removingTheLastAssignmentReleasesTheSpecialtyForDeletion() {
    UUID specialty = commands.addSpecialty("nutrition");
    UUID vet = commands.registerVet("Pat", "Lane", Set.of(specialty));
    commands.removeSpecialtyFromVet(vet, specialty);
    int before = events().size();

    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.removeSpecialtyFromVet(vet, specialty))
        .withMessage("Specialty is not assigned");
    assertThat(events()).hasSize(before);
    commands.deleteSpecialty(specialty);
    assertThat(queries.specialties()).doesNotContainKey(specialty);
    assertThat(queries.findVet(vet).specialties()).isEmpty();
    commands.deleteVet(vet);
  }

  @Test
  void readsCatalogAndDirectoryWithoutPublishing() {
    UUID type = commands.addPetType("parrot");
    UUID vet = commands.registerVet("Sam", "Hart");
    UUID second = commands.registerVet("Alex", "Hall");
    UUID surgery = commands.addSpecialty("surgery");
    UUID dentistry = commands.addSpecialty("dentistry");
    commands.assignSpecialtyToVet(vet, surgery);
    commands.assignSpecialtyToVet(vet, dentistry);
    assertThat(context.getBean(Factus.class).find(Vet.class, surgery)).isEmpty();
    var snapshots = context.getBean(SnapshotCache.class);
    snapshots.remove(SnapshotIdentifier.of(Vet.class, vet));
    snapshots.remove(SnapshotIdentifier.of(Specialty.class, surgery));
    int count = events().size();

    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(() -> assertThat(queries.petTypes()).containsEntry(type, "parrot"));
    assertThat(queries.listVets())
        .containsExactly(
            new VetView(second, "Alex", "Hall", List.of()),
            new VetView(
                vet,
                "Sam",
                "Hart",
                List.of(
                    new SpecialtyView(dentistry, "dentistry"),
                    new SpecialtyView(surgery, "surgery"))));
    assertThat(queries.findOwner(UUID.randomUUID())).isEmpty();
    assertThat(queries.petHistory(UUID.randomUUID())).isEmpty();
    queries.findOwners("");
    assertThat(snapshots.find(SnapshotIdentifier.of(PetType.class, type))).isEmpty();
    assertThat(snapshots.find(SnapshotIdentifier.of(Vet.class, vet))).isEmpty();
    assertThat(snapshots.find(SnapshotIdentifier.of(Specialty.class, surgery))).isEmpty();
    assertThat(events()).hasSize(count);
  }
}
