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
package org.factcast.example.petclinic.examples;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import org.factcast.core.spec.FactSpec;
import org.factcast.example.petclinic.PetClinicTestApplication;
import org.factcast.example.petclinic.domain.OwnerDetails;
import org.factcast.example.petclinic.domain.PetDetails;
import org.factcast.example.petclinic.events.VisitBookedV1;
import org.factcast.example.petclinic.events.VisitRescheduledV1;
import org.factcast.example.petclinic.projections.aggregates.Pet;
import org.factcast.example.petclinic.projections.aggregates.Visit;
import org.factcast.example.petclinic.service.PetClinicCommands;
import org.factcast.example.petclinic.service.PetClinicQueries;
import org.factcast.factus.Factus;
import org.factcast.factus.FilterByAggIdProperty;
import org.factcast.factus.Handler;
import org.factcast.factus.lock.LockedOperationAbortedException;
import org.factcast.factus.projection.Aggregate;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("integration")
class OptimisticFormLockingExampleTest {
  // Only this example asks the user to confirm the exact schedule they saw.
  // Capture the date and the ID of the fact that set it in the same handler.
  static final class Schedule extends Aggregate {
    private LocalDate date;
    private UUID revision;

    @Handler
    @FilterByAggIdProperty("visitId")
    private void apply(VisitBookedV1 event, UUID factId) {
      date = event.visitDate();
      revision = factId;
    }

    @Handler
    @FilterByAggIdProperty("visitId")
    private void apply(VisitRescheduledV1 event, UUID factId) {
      date = event.newVisitDate();
      revision = factId;
    }
  }

  @Test
  void detectsARescheduleEvenWhenTheDateHasChangedBack() {
    try (var clinic = PetClinicTestApplication.start(Duration.ofSeconds(30))) {
      var commands = clinic.getBean(PetClinicCommands.class);
      var queries = clinic.getBean(PetClinicQueries.class);
      var factus = clinic.getBean(Factus.class);
      var today = LocalDate.now(clinic.getBean(Clock.class));
      UUID owner =
          commands.registerOwner(new OwnerDetails("Pat", "Lee", "1 Oak St", "York", "5551111111"));
      UUID type = commands.addPetType("dog");
      UUID pet = commands.registerPet(owner, new PetDetails("Max", today.minusYears(2), type));
      UUID visit = commands.addVisit(owner, pet, today.plusDays(2), "Exam");

      // Alice opens a form. Bob moves the appointment and then moves it back.
      var original = factus.fetch(Schedule.class, visit);
      commands.rescheduleVisit(pet, visit, today.plusDays(3));
      commands.rescheduleVisit(pet, visit, original.date);

      var proposed = today.plusDays(4);
      assertThatThrownBy(() -> reschedule(factus, pet, visit, original.revision, proposed, today))
          .isInstanceOf(LockedOperationAbortedException.class)
          .hasRootCauseMessage("Review the updated appointment before saving");
      assertThat(queries.findVisit(visit).visit().visitDate()).isEqualTo(original.date);

      // Alice reviews the current schedule and submits its revision with her chosen date.
      var reviewed = factus.fetch(Schedule.class, visit);
      reschedule(factus, pet, visit, reviewed.revision, proposed, today);
      assertThat(queries.findVisit(visit).visit().visitDate()).isEqualTo(proposed);
    }
  }

  private static void reschedule(
      Factus factus,
      UUID petId,
      UUID visitId,
      UUID expectedRevision,
      LocalDate proposed,
      LocalDate today) {
    // The form revision stays fixed. Factus repeats the comparison on every lock attempt.
    factus
        .withLockOn(FactSpec.ns("petclinic").aggId(petId))
        .attempt(
            tx -> {
              var current = tx.fetch(Schedule.class, visitId);
              if (!current.revision.equals(expectedRevision)) {
                throw new IllegalStateException("Review the updated appointment before saving");
              }
              var visit = tx.fetch(Visit.class, visitId);
              var pet = tx.fetch(Pet.class, petId);
              if (visit.deleted() || pet.deleted() || !visit.petId().equals(petId)) {
                throw new IllegalStateException("Visit no longer available for this pet");
              }
              pet.requireLiving();
              tx.publish(visit.reschedule(pet.ownerId(), proposed, today));
            });
  }
}
