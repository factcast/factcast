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
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.factcast.core.Fact;
import org.factcast.core.FactCast;
import org.factcast.core.spec.FactSpec;
import org.factcast.core.subscription.SubscriptionRequest;
import org.factcast.example.petclinic.PetClinicTestApplication;
import org.factcast.example.petclinic.domain.OwnerDetails;
import org.factcast.example.petclinic.domain.PetDetails;
import org.factcast.example.petclinic.events.*;
import org.factcast.example.petclinic.projections.*;
import org.factcast.example.petclinic.projections.aggregates.*;
import org.factcast.example.petclinic.service.views.PetView;
import org.factcast.example.petclinic.service.views.VetView;
import org.factcast.example.petclinic.service.views.VisitView;
import org.factcast.factus.Factus;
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

  @BeforeAll
  void startClinic() {
    context = PetClinicTestApplication.start(Duration.ofMillis(500));
    commands = commandsOn(TODAY);
    queries = context.getBean(PetClinicQueries.class);
  }

  @AfterAll
  void stopClinic() {
    if (context != null) {
      context.close();
    }
  }

  private PetClinicCommands commandsOn(LocalDate date) {
    Clock clock = Clock.fixed(date.atStartOfDay().toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    return new PetClinicCommands(
        context.getBean(Factus.class), clock, context.getBean(PetIndex.class));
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
    var delayed = registerBeforeFirstWrite(spy(context.getBean(Factus.class)), "alex");

    assertThatIllegalArgumentException()
        .isThrownBy(() -> delayed.createUser("alex", null, true, Set.of("ROLE_ADMIN")))
        .withMessage("Username already exists");

    var after = events();
    assertThat(after).hasSize(before + 1);
    assertThat(after.getLast().type()).isEqualTo("UserCreated");
    assertThat(after.getLast().jsonPayload())
        .contains("alex", "ROLE_STAFF")
        .doesNotContain("ROLE_ADMIN");
  }

  @Test
  void retriesTheSameRegistrationWhenAnotherRequestClaimsADifferentUsername() {
    int before = events().size();
    var factus = spy(context.getBean(Factus.class));
    var delayed = registerBeforeFirstWrite(factus, "jamie");

    delayed.createUser("robin", "test-password", true, Set.of());

    var attempts = ArgumentCaptor.forClass(UserCreatedV1.class);
    verify(factus, times(2)).toFact(attempts.capture());
    assertThat(attempts.getAllValues()).containsOnly(attempts.getValue());
    assertThat(events()).hasSize(before + 2);
    var users = factus.fetch(UserIndex.class);
    assertThat(users.contains("jamie")).isTrue();
    assertThat(users.contains("robin")).isTrue();
  }

  private PetClinicCommands registerBeforeFirstWrite(Factus delayed, String username) {
    // Factus serializes after checking the username and before the conditional write.
    // Commit a competing command in that window on the first attempt only.
    doAnswer(
            call -> {
              CompletableFuture.runAsync(
                      () -> commands.createUser(username, null, true, Set.of("ROLE_STAFF")))
                  .get(10, TimeUnit.SECONDS);
              return call.callRealMethod();
            })
        .doCallRealMethod()
        .when(delayed)
        .toFact(any(UserCreatedV1.class));
    return new PetClinicCommands(delayed, Clock.systemUTC(), context.getBean(PetIndex.class));
  }

  @Test
  void petIndexFollowsIndependentPublicationsAndCascadingDeletes() throws TimeoutException {
    var index = context.getBean(PetIndex.class);
    var factus = context.getBean(Factus.class);
    UUID owner = commands.registerOwner(LEE);
    UUID pet = UUID.randomUUID();
    var registered = new PetRegisteredV1(owner, pet, "Polly", TODAY, "bird");
    var factId = factus.publish(registered, Fact::id);
    factus.waitFor(index, factId, Duration.ofSeconds(5));

    assertThat(index.find(pet).orElseThrow().details().name()).isEqualTo("Polly");
    assertThat(queries.findOwner(owner).orElseThrow().pets())
        .containsExactly(index.find(pet).orElseThrow());
    commands.deleteOwner(owner);
    assertThat(index.find(pet)).isEmpty();
  }

  @Test
  void keepsPetAndVisitHistoryAcrossOwnershipChanges() {
    commands.addPetType("dog");
    UUID previous = commands.registerOwner(LEE);
    UUID current = commands.registerOwner(LEE);
    var updated = new OwnerDetails("Pat", "Grant", "2 Main St", "Madison", "5551234567");
    UUID pet = commands.registerPet(previous, new PetDetails("Max", TODAY.minusYears(2), "dog"));
    commands.editOwner(previous, updated);
    var dog = new PetDetails("Buddy", TODAY.minusYears(2), "dog");
    commands.editPet(pet, dog);
    UUID visit = commands.bookVisit(pet, TODAY.plusDays(2), "Checkup");
    commands.rescheduleVisit(visit, TODAY.plusDays(3));
    var before = queries.findOwners("gra").getFirst();
    assertThat(before.details()).isEqualTo(updated);
    assertThat(before.pets()).extracting(PetView::petId).containsExactly(pet);

    commands.transferOwnership(pet, current);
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
    assertThat(factus.find(Owner.class, pet)).isEmpty();
    assertThat(factus.find(Pet.class, previous)).isEmpty();
    assertThat(factus.find(Visit.class, pet)).isEmpty();
    assertThat(factus.find(Visit.class, previous)).isEmpty();
    assertThat(before.pets().getFirst().ownerId()).isEqualTo(previous);
    VisitView booking = queries.petHistory(pet).orElseThrow().visits().getFirst();
    assertThat(booking.scheduledDates()).containsExactly(TODAY.plusDays(2), TODAY.plusDays(3));
    assertThat(booking.statusOn(TODAY.plusDays(5))).isEqualTo(VisitView.Status.UNCONFIRMED);
    laterCommands.completeVisit(visit, TODAY.plusDays(3));
    assertThat(events().getLast().aggIds()).containsExactlyInAnyOrder(current, pet, visit);
    laterCommands.recordPetDeath(pet, TODAY.plusDays(4));

    // The subscribed lookup stays current without rebuilding either aggregate.
    var snapshots = context.getBean(SnapshotCache.class);
    snapshots.remove(SnapshotIdentifier.of(Pet.class, pet));
    snapshots.remove(SnapshotIdentifier.of(Visit.class, visit));
    var history = queries.petHistory(pet).orElseThrow();
    assertThat(snapshots.find(SnapshotIdentifier.of(Pet.class, pet))).isEmpty();
    assertThat(snapshots.find(SnapshotIdentifier.of(Visit.class, visit))).isEmpty();
    assertThat(factus.fetch(Pet.class, pet).ownerId()).isEqualTo(current);
    assertThat(factus.fetch(Visit.class, visit).completedOn()).isEqualTo(TODAY.plusDays(3));
    assertThat(history.pet().ownerId()).isEqualTo(current);
    assertThat(history.pet().visitIds()).containsExactly(visit);
    assertThat(history.visits().getFirst().scheduledDates()).isEqualTo(booking.scheduledDates());
    assertThat(history.pet().diedOn()).isEqualTo(TODAY.plusDays(4));
    assertThat(history.visits().getFirst().completedOn()).isEqualTo(TODAY.plusDays(3));
    assertThat(history.visits().getFirst().statusOn(TODAY.plusDays(5)))
        .isEqualTo(VisitView.Status.COMPLETED);
  }

  @Test
  void checksPetNamesWithinEachOwnerAndRejectsInvalidChangesWithoutPublication() {
    commands.addPetType("cat");
    UUID first = commands.registerOwner(LEE);
    UUID second = commands.registerOwner(LEE);
    var max = new PetDetails("Max", TODAY, "cat");
    UUID pet = commands.registerPet(first, max);
    commands.registerPet(second, max);
    UUID other = commands.registerPet(first, new PetDetails("Luna", TODAY, "cat"));
    int count = events().size();

    assertThatIllegalArgumentException().isThrownBy(() -> commands.registerPet(first, max));
    assertThatIllegalArgumentException().isThrownBy(() -> commands.editPet(other, max));
    assertThatIllegalArgumentException().isThrownBy(() -> commands.transferOwnership(pet, second));
    assertThatIllegalArgumentException()
        .isThrownBy(
            () -> commands.registerPet(first, new PetDetails("Milo", TODAY.plusDays(1), "cat")));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.registerPet(first, new PetDetails("Milo", TODAY, "unknown")));
    assertThat(queries.findOwner(first).orElseThrow().pets())
        .extracting(PetView::petId)
        .containsExactly(other, pet);
    assertThat(events()).hasSize(count);
  }

  @Test
  void retainsCancelledBookingsAndRejectsFurtherChanges() {
    commands.addPetType("rabbit");
    UUID owner = commands.registerOwner(LEE);
    UUID pet = commands.registerPet(owner, new PetDetails("Pip", TODAY, "rabbit"));
    UUID visit = commands.bookVisit(pet, TODAY.plusDays(1), "Checkup");
    commands.cancelVisit(visit);
    var cancelled = queries.petHistory(pet).orElseThrow().visits().getFirst();
    assertThat(cancelled.cancelledOn()).isEqualTo(TODAY);
    assertThat(cancelled.statusOn(TODAY)).isEqualTo(VisitView.Status.CANCELLED);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.rescheduleVisit(visit, TODAY.plusDays(2)));
    assertThatIllegalArgumentException().isThrownBy(() -> commands.completeVisit(visit, TODAY));
    commands.recordPetDeath(pet, TODAY);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.bookVisit(pet, TODAY.plusDays(1), "Checkup"));
  }

  @Test
  void scopesVisitHistoryToOnePetAndKeepsOwnerLookupsIndependentOfAggregates() {
    commands.addPetType("hamster");
    UUID owner = commands.registerOwner(LEE);
    UUID first = commands.registerPet(owner, new PetDetails("Pip", TODAY, "hamster"));
    UUID second = commands.registerPet(owner, new PetDetails("Dot", TODAY, "hamster"));
    UUID visit = commands.bookVisit(first, TODAY.plusDays(2), "Checkup");
    commands.bookVisit(second, TODAY.plusDays(1), "Follow-up");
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
  void scheduledRefreshPicksUpIndependentRegistrationsWithoutAQuery() {
    var index = context.getBean(VetIndex.class);
    var before = queries.listVets();
    var id = UUID.randomUUID();
    var vet = new VetView(id, "Robin", "Stone", List.of());

    context.getBean(Factus.class).publish(new VetRegisteredV1(id, vet.firstName(), vet.lastName()));

    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(() -> assertThat(index.all()).contains(vet));
    assertThat(before).doesNotContain(vet);
    assertThat(queries.listVets()).contains(vet);
    commands.deleteVet(id);
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(() -> assertThat(index.all()).doesNotContain(vet));
  }

  @Test
  void checksCurrentAssignmentsBeforeDeletingASpecialty() {
    UUID specialty = commands.addSpecialty("cardiology");
    UUID vet = commands.registerVet("Jordan", "Wells");
    context.getBean(Factus.class).publish(new SpecialtyAssignedToVetV1(vet, specialty));

    assertThatIllegalArgumentException()
        .isThrownBy(() -> commands.deleteSpecialty(specialty))
        .withMessage("Specialty is in use");

    commands.deleteVet(vet);
    commands.deleteSpecialty(specialty);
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

    assertThat(queries.listPetTypes()).isSorted().contains("parrot");
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () ->
                assertThat(queries.listVets())
                    .containsExactly(
                        new VetView(second, "Alex", "Hall", List.of()),
                        new VetView(vet, "Sam", "Hart", List.of("dentistry", "surgery"))));
    assertThat(queries.findOwner(UUID.randomUUID())).isEmpty();
    assertThat(queries.petHistory(UUID.randomUUID())).isEmpty();
    queries.findOwners("");
    assertThat(snapshots.find(SnapshotIdentifier.of(PetType.class, type))).isEmpty();
    assertThat(snapshots.find(SnapshotIdentifier.of(Vet.class, vet))).isEmpty();
    assertThat(snapshots.find(SnapshotIdentifier.of(Specialty.class, surgery))).isEmpty();
    assertThat(events()).hasSize(count);
  }
}
