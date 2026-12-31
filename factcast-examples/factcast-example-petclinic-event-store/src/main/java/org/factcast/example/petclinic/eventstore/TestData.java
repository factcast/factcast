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
package org.factcast.example.petclinic.eventstore;

import static java.util.UUID.randomUUID;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.factcast.core.Fact;
import org.factcast.core.FactCast;
import org.factcast.core.lock.Attempt;
import org.factcast.core.spec.FactSpec;
import org.factcast.example.petclinic.events.*;
import org.factcast.factus.event.EventObject;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
final class TestData implements CommandLineRunner {
  private final FactCast factCast;

  @Override
  public void run(String... args) throws Exception {
    // Check inside the lock so concurrent startups cannot both seed the clinic.
    factCast
        .lock(FactSpec.ns("petclinic"))
        .attempt(
            () ->
                factCast.store().latestSerial() == 0
                    ? Attempt.publish(
                        events(LocalDate.now()).stream()
                            .map(event -> Fact.buildFrom(event).build())
                            .toList())
                    : Attempt.withoutPublication());
  }

  private static List<EventObject> events(LocalDate today) {
    UUID surgery = randomUUID(), dentistry = randomUUID(), imaging = randomUUID();
    UUID patel = randomUUID(), reed = randomUUID(), chen = randomUUID();
    UUID maya = randomUUID(), ben = randomUUID(), lina = randomUUID();
    UUID luna = randomUUID(),
        cleo = randomUUID(),
        pip = randomUUID(),
        barney = randomUUID(),
        milo = randomUUID();

    UUID seniorExam = randomUUID(), mobility = randomUUID(), booster = randomUUID();
    UUID teeth = randomUUID(), weight = randomUUID(), followUp = randomUUID();
    UUID earExam = randomUUID(), nails = randomUUID(), checkup = randomUUID();
    return List.of(
        new PetTypeAddedV1(randomUUID(), "dog"),
        new PetTypeAddedV1(randomUUID(), "cat"),
        new PetTypeAddedV1(randomUUID(), "rabbit"),
        new SpecialtyAddedV1(surgery, "surgery"),
        new SpecialtyAddedV1(dentistry, "dentistry"),
        new SpecialtyAddedV1(imaging, "radiology"),
        new VetRegisteredV1(patel, "Riya", "Patel"),
        new VetRegisteredV1(reed, "Owen", "Reed"),
        new VetRegisteredV1(chen, "Mei", "Chen"),
        new SpecialtyAssignedToVetV1(patel, surgery),
        new SpecialtyAssignedToVetV1(patel, imaging),
        new SpecialtyAssignedToVetV1(reed, dentistry),
        new OwnerRegisteredV1(maya, "Maya", "Ortiz", "14 Lake St", "Madison", "6085550101"),
        new OwnerRegisteredV1(ben, "Ben", "Fischer", "8 Oak Ave", "Monona", "6085550102"),
        new OwnerRegisteredV1(lina, "Lina", "Park", "37 Pine Rd", "Madison", "6085550103"),
        new OwnerDetailsChangedV1(maya, "Maya", "Ortiz", "25 Elm St", "Madison", "6085550101"),
        new OwnerDetailsChangedV1(ben, "Ben", "Fischer", "8 Oak Ave", "Monona", "6085550104"),
        new PetRegisteredV1(maya, luna, "Lulu", today.minusYears(4), "dog"),
        new PetRegisteredV1(maya, cleo, "Cleo", today.minusYears(17), "cat"),
        new PetRegisteredV1(ben, pip, "Pip", today.minusYears(3), "rabbit"),
        new PetRegisteredV1(ben, barney, "Barney", today.minusYears(14), "dog"),
        new PetRegisteredV1(lina, milo, "Milo", today.minusYears(6), "cat"),
        new PetDetailsChangedV1(maya, luna, "Luna", today.minusYears(4), "dog"),
        new PetDetailsChangedV1(lina, milo, "Milo", today.minusYears(5), "cat"),
        new VisitBookedV1(maya, cleo, seniorExam, today.minusDays(210), "Senior wellness exam"),
        new VisitCompletedV1(maya, cleo, seniorExam, today.minusDays(210)),
        new VisitBookedV1(ben, barney, mobility, today.minusDays(180), "Mobility assessment"),
        new VisitCompletedV1(ben, barney, mobility, today.minusDays(180)),
        new VisitBookedV1(maya, luna, booster, today.minusDays(150), "Vaccination booster"),
        new VisitCompletedV1(maya, luna, booster, today.minusDays(150)),
        new VisitBookedV1(ben, pip, teeth, today.minusDays(120), "Dental exam"),
        new VisitRescheduledV1(ben, pip, teeth, today.minusDays(120), today.minusDays(115)),
        new VisitCompletedV1(ben, pip, teeth, today.minusDays(115)),
        new PetDeceasedV1(maya, cleo, today.minusDays(100)),
        new PetOwnershipTransferredV1(maya, ben, luna, today.minusDays(90)),
        new PetOwnershipTransferredV1(ben, maya, pip, today.minusDays(85)),
        new VisitBookedV1(lina, milo, weight, today.minusDays(70), "Weight check"),
        new VisitCompletedV1(lina, milo, weight, today.minusDays(70)),
        new VisitBookedV1(ben, barney, followUp, today.minusDays(45), "Arthritis follow-up"),
        new VisitCancelledV1(ben, barney, followUp, today.minusDays(50)),
        new PetDeceasedV1(ben, barney, today.minusDays(49)),
        new VisitBookedV1(ben, luna, earExam, today.minusDays(30), "Ear exam"),
        new VisitCompletedV1(ben, luna, earExam, today.minusDays(30)),
        new VisitBookedV1(maya, pip, nails, today.minusDays(14), "Nail trim"),
        new VisitCancelledV1(maya, pip, nails, today.minusDays(16)),
        new VisitBookedV1(lina, milo, randomUUID(), today.minusDays(3), "Nutrition review"),
        new VisitBookedV1(ben, luna, randomUUID(), today.plusDays(4), "Ear recheck"),
        new VisitBookedV1(maya, pip, checkup, today.plusDays(8), "Annual checkup"),
        new VisitRescheduledV1(maya, pip, checkup, today.plusDays(8), today.plusDays(10)),
        new VisitBookedV1(lina, milo, randomUUID(), today.plusDays(21), "Dental cleaning"));
  }
}
