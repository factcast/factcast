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
package org.factcast.example.petclinic.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;
import org.everit.json.schema.loader.SchemaLoader;
import org.factcast.core.Fact;
import org.factcast.factus.event.DefaultEventSerializer;
import org.factcast.factus.event.EventObject;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

class PetClinicEventTest {
  private final UUID ownerId = UUID.randomUUID();
  private final UUID petId = UUID.randomUUID();

  @Test
  void petTypesAreAvailableBeforeTheFirstPetIsRegistered() throws IOException {
    UUID petTypeId = UUID.randomUUID();
    var added = PetTypeAddedV1.builder().petTypeId(petTypeId).name("dog").build();

    assertEvent(added, "PetTypeAdded", petTypeId);
  }

  @Test
  void vetRegistrationDoesNotRequireASpecialty() throws IOException {
    UUID vetId = UUID.randomUUID();
    var vet = VetRegisteredV1.builder().vetId(vetId).firstName("Samira").lastName("Lee").build();

    assertEvent(vet, "VetRegistered", vetId);
  }

  @Test
  void specialtyAssignmentBelongsToBothTheVetAndTheSpecialty() throws IOException {
    UUID vetId = UUID.randomUUID();
    UUID specialtyId = UUID.randomUUID();
    var specialty = SpecialtyAddedV1.builder().specialtyId(specialtyId).name("surgery").build();
    var assignment =
        SpecialtyAssignedToVetV1.builder().vetId(vetId).specialtyId(specialtyId).build();

    assertEvent(specialty, "SpecialtyAdded", specialtyId);
    assertEvent(assignment, "SpecialtyAssignedToVet", vetId, specialtyId);
  }

  @Test
  void ownerEventsPreserveContactDetails() throws IOException {
    var registered =
        OwnerRegisteredV1.builder()
            .ownerId(ownerId)
            .firstName("Jo")
            .lastName("Smith")
            .address("1 Main St")
            .city("Madison")
            .telephone("0123456789")
            .build();
    var changed =
        OwnerDetailsChangedV1.builder()
            .ownerId(ownerId)
            .firstName("Jo")
            .lastName("Smith")
            .address("2 Oak St")
            .city("Madison")
            .telephone("0123456789")
            .build();

    assertEvent(registered, "OwnerRegistered", ownerId);
    assertEvent(changed, "OwnerDetailsChanged", ownerId);
  }

  @Test
  void petEventsKeepTheSameIdentityAcrossARename() throws IOException {
    LocalDate birthDate = LocalDate.of(2020, 2, 29);
    var registered =
        PetRegisteredV1.builder()
            .ownerId(ownerId)
            .petId(petId)
            .name("Max")
            .birthDate(birthDate)
            .petType("dog")
            .build();
    var renamed =
        PetDetailsChangedV1.builder()
            .ownerId(ownerId)
            .petId(petId)
            .name("Sam")
            .birthDate(birthDate)
            .petType("dog")
            .build();

    assertThat(assertEvent(registered, "PetRegistered", ownerId, petId))
        .contains("\"birthDate\":\"2020-02-29\"");
    assertThat(assertEvent(renamed, "PetDetailsChanged", ownerId, petId))
        .contains("\"birthDate\":\"2020-02-29\"");
  }

  @Test
  void ownershipTransferAppearsInBothOwnerHistoriesAndThePetsHistory() throws IOException {
    UUID newOwnerId = UUID.randomUUID();
    var transferred =
        PetOwnershipTransferredV1.builder()
            .previousOwnerId(ownerId)
            .newOwnerId(newOwnerId)
            .petId(petId)
            .transferredOn(LocalDate.of(2023, 10, 12))
            .build();

    assertThat(assertEvent(transferred, "PetOwnershipTransferred", ownerId, newOwnerId, petId))
        .contains("\"transferredOn\":\"2023-10-12\"");
  }

  @Test
  void ownershipTransferRequiresDifferentOwners() {
    var transfer =
        PetOwnershipTransferredV1.builder()
            .previousOwnerId(ownerId)
            .newOwnerId(ownerId)
            .petId(petId)
            .transferredOn(LocalDate.of(2023, 10, 12));

    assertThatIllegalArgumentException().isThrownBy(transfer::build);
  }

  @Test
  void petDeathRecordsTheDateOfDeathAndOwnerAtThatTime() throws IOException {
    var deceased =
        PetDeceasedV1.builder()
            .ownerId(ownerId)
            .petId(petId)
            .diedOn(LocalDate.of(2024, 2, 14))
            .build();

    assertThat(assertEvent(deceased, "PetDeceased", ownerId, petId))
        .contains("\"diedOn\":\"2024-02-14\"");
  }

  @Test
  void bookingCanBeReplayedAfterTheVisitDate() throws IOException {
    UUID visitId = UUID.randomUUID();
    var booked =
        VisitBookedV1.builder()
            .ownerId(ownerId)
            .petId(petId)
            .visitId(visitId)
            .visitDate(LocalDate.of(2023, 5, 1))
            .description("Checkup")
            .build();

    assertThat(assertEvent(booked, "VisitBooked", ownerId, petId, visitId))
        .contains("\"visitDate\":\"2023-05-01\"");
  }

  @Test
  void cancellationRecordsWhenTheVisitWasCalledOff() throws IOException {
    UUID visitId = UUID.randomUUID();
    var cancelled =
        VisitCancelledV1.builder()
            .ownerId(ownerId)
            .petId(petId)
            .visitId(visitId)
            .cancelledOn(LocalDate.of(2023, 4, 29))
            .build();

    assertThat(assertEvent(cancelled, "VisitCancelled", ownerId, petId, visitId))
        .contains("\"cancelledOn\":\"2023-04-29\"");
  }

  @Test
  void reschedulingPreservesBothDatesForTheSameVisit() throws IOException {
    UUID visitId = UUID.randomUUID();
    var rescheduled =
        VisitRescheduledV1.builder()
            .ownerId(ownerId)
            .petId(petId)
            .visitId(visitId)
            .previousVisitDate(LocalDate.of(2023, 5, 1))
            .newVisitDate(LocalDate.of(2023, 5, 4))
            .build();

    assertThat(assertEvent(rescheduled, "VisitRescheduled", ownerId, petId, visitId))
        .contains("\"previousVisitDate\":\"2023-05-01\"", "\"newVisitDate\":\"2023-05-04\"");
  }

  @Test
  void completionRecordsWhenTheVisitTookPlace() throws IOException {
    UUID visitId = UUID.randomUUID();
    var completed =
        VisitCompletedV1.builder()
            .ownerId(ownerId)
            .petId(petId)
            .visitId(visitId)
            .completedOn(LocalDate.of(2023, 5, 4))
            .build();

    assertThat(assertEvent(completed, "VisitCompleted", ownerId, petId, visitId))
        .contains("\"completedOn\":\"2023-05-04\"");
  }

  @Test
  void bookingRequiresAPetId() {
    var booking =
        VisitBookedV1.builder()
            .ownerId(ownerId)
            .visitId(UUID.randomUUID())
            .visitDate(LocalDate.of(2023, 5, 1))
            .description("Checkup");

    assertThatNullPointerException().isThrownBy(booking::build).withMessageContaining("petId");
  }

  private String assertEvent(EventObject event, String type, UUID... aggregateIds)
      throws IOException {
    Fact fact = Fact.buildFrom(event).build();
    assertThat(fact.ns()).isEqualTo("petclinic");
    assertThat(fact.type()).isEqualTo(type);
    assertThat(fact.version()).isEqualTo(1);
    assertThat(fact.aggIds()).containsExactlyInAnyOrder(aggregateIds);

    String path =
        "schema-registry/%s/%s/%d/schema.json".formatted(fact.ns(), fact.type(), fact.version());
    String schema = new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    SchemaLoader.load(new JSONObject(schema)).validate(new JSONObject(fact.jsonPayload()));

    var serializer = new DefaultEventSerializer(new ObjectMapper());
    assertThat(serializer.deserialize(event.getClass(), fact.jsonPayload())).isEqualTo(event);
    return fact.jsonPayload();
  }
}
