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
    UUID dog = randomUUID(), cat = randomUUID(), rabbit = randomUUID();
    UUID bird = randomUUID(), hamster = randomUUID();
    UUID surgery = randomUUID(), dentistry = randomUUID(), imaging = randomUUID();
    UUID avian = randomUUID(), exotics = randomUUID();
    UUID patel = randomUUID(), reed = randomUUID(), chen = randomUUID();
    UUID gray = randomUUID(), singh = randomUUID();
    UUID maya = randomUUID(), ben = randomUUID(), lina = randomUUID();
    UUID jo = randomUUID(), leo = randomUUID();
    UUID sunny = randomUUID(), hazel = randomUUID();
    UUID luna = randomUUID(),
        cleo = randomUUID(),
        pip = randomUUID(),
        barney = randomUUID(),
        milo = randomUUID();

    UUID seniorExam = randomUUID(), mobility = randomUUID(), booster = randomUUID();
    UUID teeth = randomUUID(), weight = randomUUID(), followUp = randomUUID();
    UUID earExam = randomUUID(), nails = randomUUID(), checkup = randomUUID();
    UUID beakExam = randomUUID(), initialExam = randomUUID();
    return List.of(
        new PetTypeAddedV1(dog, "canine"),
        new PetTypeAddedV1(cat, "feline"),
        new PetTypeAddedV1(rabbit, "rabbit"),
        new PetTypeAddedV1(bird, "bird"),
        new PetTypeAddedV1(hamster, "hamster"),
        new SpecialtyAddedV1(surgery, "general surgery"),
        new SpecialtyAddedV1(dentistry, "dentistry"),
        new SpecialtyAddedV1(imaging, "diagnostic imaging"),
        new SpecialtyAddedV1(avian, "avian medicine"),
        new SpecialtyAddedV1(exotics, "exotic animal medicine"),
        new VetRegisteredV1(patel, "Ria", "Patel"),
        new VetRegisteredV1(reed, "Owen", "Reed"),
        new VetRegisteredV1(chen, "May", "Chen"),
        new VetRegisteredV1(gray, "Iris", "Gray"),
        new VetRegisteredV1(singh, "Amit", "Singh"),
        new SpecialtyAssignedToVetV1(patel, surgery),
        new SpecialtyAssignedToVetV1(patel, imaging),
        new SpecialtyAssignedToVetV1(reed, dentistry),
        new SpecialtyAssignedToVetV1(gray, avian),
        new SpecialtyAssignedToVetV1(singh, exotics),
        // Correcting a name preserves existing assignments in both directions.
        new VetRenamedV1(patel, "Riya", "Patel"),
        new VetRenamedV1(chen, "Mei", "Chen"),
        new SpecialtyRenamedV1(surgery, "surgery"),
        new SpecialtyRenamedV1(imaging, "radiology"),
        new OwnerRegisteredV1(maya, "Maya", "Ortiz", "14 Lake St", "Madison", "6085550101"),
        new OwnerRegisteredV1(ben, "Ben", "Fischer", "8 Oak Ave", "Monona", "6085550102"),
        new OwnerRegisteredV1(lina, "Lina", "Park", "37 Pine Rd", "Madison", "6085550103"),
        new OwnerRegisteredV1(jo, "Jo", "Hill", "12 Main St", "Madison", "6085550105"),
        new OwnerRegisteredV1(leo, "Leo", "Bell", "9 Elm St", "Monona", "6085550106"),
        new OwnerDetailsChangedV1(maya, "Maya", "Ortiz", "25 Elm St", "Madison", "6085550101"),
        new OwnerDetailsChangedV1(ben, "Ben", "Fischer", "8 Oak Ave", "Monona", "6085550104"),
        new PetRegisteredV1(maya, luna, "Lulu", today.minusYears(4), dog),
        new PetRegisteredV1(maya, cleo, "Cleo", today.minusYears(17), cat),
        new PetRegisteredV1(ben, pip, "Pip", today.minusYears(3), rabbit),
        new PetRegisteredV1(ben, barney, "Barney", today.minusYears(14), dog),
        new PetRegisteredV1(lina, milo, "Milo", today.minusYears(6), cat),
        new PetRegisteredV1(jo, sunny, "Sunny", today.minusYears(3), bird),
        new PetRegisteredV1(leo, hazel, "Hazel", today.minusYears(1), hamster),
        new PetTypeRenamedV1(dog, "dog"),
        new PetTypeRenamedV1(cat, "cat"),
        new PetDetailsChangedV1(maya, luna, "Luna", today.minusYears(4), dog),
        new PetDetailsChangedV1(lina, milo, "Milo", today.minusYears(5), cat),
        new VisitBookedV1(jo, sunny, beakExam, today.minusDays(230), "Beak exam"),
        new VisitBookedV1(leo, hazel, initialExam, today.minusDays(220), "First exam"),
        new VisitBookedV1(maya, cleo, seniorExam, today.minusDays(210), "Wellness exam"),
        new VisitCompletedV1(maya, cleo, seniorExam, today.minusDays(210)),
        new VisitDescriptionChangedV1(maya, cleo, seniorExam, "Senior wellness exam"),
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
        new VisitBookedV1(maya, pip, checkup, today.plusDays(8), "Checkup"),
        new VisitRescheduledV1(maya, pip, checkup, today.plusDays(8), today.plusDays(10)),
        new VisitDescriptionChangedV1(maya, pip, checkup, "Annual checkup"),
        new VisitBookedV1(lina, milo, randomUUID(), today.plusDays(21), "Dental cleaning"),
        // The clinic stops treating birds and hamsters. Remove dependents before their parents.
        new VisitDeletedV1(jo, sunny, beakExam),
        new PetDeletedV1(jo, sunny),
        new OwnerDeletedV1(jo),
        new VisitDeletedV1(leo, hazel, initialExam),
        new PetDeletedV1(leo, hazel),
        new OwnerDeletedV1(leo),
        new PetTypeDeletedV1(bird),
        new PetTypeDeletedV1(hamster),
        new SpecialtyRemovedFromVetV1(gray, avian),
        new SpecialtyRemovedFromVetV1(singh, exotics),
        new SpecialtyDeletedV1(avian),
        new SpecialtyDeletedV1(exotics),
        new VetDeletedV1(gray),
        new VetDeletedV1(singh),
        new UserCreatedV1(randomUUID(), "reception"),
        new UserCreatedV1(randomUUID(), "clinician"));
  }
}
