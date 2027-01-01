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
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.everit.json.schema.Schema;
import org.everit.json.schema.ValidationException;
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
  private final UUID petTypeId = UUID.randomUUID();

  @Test
  void petTypesAreAvailableBeforeTheFirstPetIsRegistered() throws IOException {
    var added = PetTypeAddedV1.builder().petTypeId(petTypeId).name("dog").build();

    assertEvent(added, "PetTypeAdded", petTypeId);
  }

  @Test
  void petTypeRenameAndDeletionKeepTheSameTypeId() throws IOException {
    assertEvent(new PetTypeRenamedV1(petTypeId, "canine"), "PetTypeRenamed", petTypeId);
    assertEvent(new PetTypeDeletedV1(petTypeId), "PetTypeDeleted", petTypeId);
  }

  @Test
  void vetRegistrationDoesNotRequireASpecialty() throws IOException {
    UUID vetId = UUID.randomUUID();
    var vet = VetRegisteredV1.builder().vetId(vetId).firstName("Samira").lastName("Lee").build();

    assertEvent(vet, "VetRegistered", vetId);
  }

  @Test
  void deletingAVetOnlyIdentifiesTheVet() throws IOException {
    UUID vetId = UUID.randomUUID();

    assertEvent(new VetDeletedV1(vetId), "VetDeleted", vetId);
  }

  @Test
  void renamingAVetCannotReplaceSpecialtyAssignments() throws IOException {
    UUID vetId = UUID.randomUUID();
    var renamed = VetRenamedV1.builder().vetId(vetId).firstName("Samira").lastName("Li").build();

    String payload = assertEvent(renamed, "VetRenamed", vetId);
    var schema = schemaFor(Fact.buildFrom(renamed).build());
    var withAssignments = new JSONObject(payload).put("specialtyIds", List.of());
    assertThatThrownBy(() -> schema.validate(withAssignments))
        .isInstanceOf(ValidationException.class);
  }

  @Test
  void specialtyAssignmentAndRemovalBelongToBothTheVetAndTheSpecialty() throws IOException {
    UUID vetId = UUID.randomUUID();
    UUID specialtyId = UUID.randomUUID();
    var specialty = SpecialtyAddedV1.builder().specialtyId(specialtyId).name("surgery").build();
    var assignment =
        SpecialtyAssignedToVetV1.builder().vetId(vetId).specialtyId(specialtyId).build();
    var removal = SpecialtyRemovedFromVetV1.builder().vetId(vetId).specialtyId(specialtyId).build();

    assertEvent(specialty, "SpecialtyAdded", specialtyId);
    assertEvent(assignment, "SpecialtyAssignedToVet", vetId, specialtyId);
    assertEvent(removal, "SpecialtyRemovedFromVet", vetId, specialtyId);
  }

  @Test
  void specialtyRenameAndDeletionKeepTheSameSpecialtyId() throws IOException {
    UUID specialtyId = UUID.randomUUID();

    assertEvent(
        new SpecialtyRenamedV1(specialtyId, "dental surgery"), "SpecialtyRenamed", specialtyId);
    assertEvent(new SpecialtyDeletedV1(specialtyId), "SpecialtyDeleted", specialtyId);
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
  void cascadingDeletionsIdentifyEachAffectedAggregate() throws IOException {
    UUID visitId = UUID.randomUUID();

    assertEvent(
        new VisitDeletedV1(ownerId, petId, visitId), "VisitDeleted", ownerId, petId, visitId);
    assertEvent(new PetDeletedV1(ownerId, petId), "PetDeleted", ownerId, petId);
    assertEvent(new OwnerDeletedV1(ownerId), "OwnerDeleted", ownerId);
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
            .petTypeId(petTypeId)
            .build();
    var renamed =
        PetDetailsChangedV1.builder()
            .ownerId(ownerId)
            .petId(petId)
            .name("Sam")
            .birthDate(birthDate)
            .petTypeId(petTypeId)
            .build();

    assertThat(assertEvent(registered, "PetRegistered", ownerId, petId, petTypeId))
        .contains("\"birthDate\":\"2020-02-29\"");
    assertThat(assertEvent(renamed, "PetDetailsChanged", ownerId, petId, petTypeId))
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
  void historicalTransfersWithTheSameOwnerCanStillBeReplayed() throws IOException {
    String payload =
        """
        {
          "previousOwnerId": "%s",
          "newOwnerId": "%s",
          "petId": "%s",
          "transferredOn": "2023-10-12"
        }
        """
            .formatted(ownerId, ownerId, petId);

    var transfer = new ObjectMapper().readValue(payload, PetOwnershipTransferredV1.class);

    assertThat(transfer.aggregateIds()).containsExactlyInAnyOrder(ownerId, petId);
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
  void descriptionChangesCannotIncludeAnAppointmentDate() throws IOException {
    UUID visitId = UUID.randomUUID();
    var changed =
        VisitDescriptionChangedV1.builder()
            .ownerId(ownerId)
            .petId(petId)
            .visitId(visitId)
            .description("Annual checkup")
            .build();

    String payload = assertEvent(changed, "VisitDescriptionChanged", ownerId, petId, visitId);
    var schema = schemaFor(Fact.buildFrom(changed).build());
    var withDate = new JSONObject(payload).put("visitDate", "2023-05-01");
    assertThatThrownBy(() -> schema.validate(withDate)).isInstanceOf(ValidationException.class);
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

    String payload = assertEvent(rescheduled, "VisitRescheduled", ownerId, petId, visitId);
    assertThat(payload)
        .contains("\"previousVisitDate\":\"2023-05-01\"", "\"newVisitDate\":\"2023-05-04\"");
    var schema = schemaFor(Fact.buildFrom(rescheduled).build());
    var withDescription = new JSONObject(payload).put("description", "Annual checkup");
    assertThatThrownBy(() -> schema.validate(withDescription))
        .isInstanceOf(ValidationException.class);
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

  @Test
  void ownerSchemasRejectBlankContactDetails() throws IOException {
    String[] fields = {"firstName", "lastName", "address", "city", "telephone"};
    assertRejectsBlank(
        new OwnerRegisteredV1(ownerId, "Jo", "Smith", "1 Main St", "Madison", "0123456789"),
        fields);
    assertRejectsBlank(
        new OwnerDetailsChangedV1(ownerId, "Jo", "Smith", "2 Oak St", "Madison", "0123456789"),
        fields);
  }

  @Test
  void petSchemasRequireNonBlankNamesAndPetTypeUuids() throws IOException {
    LocalDate born = LocalDate.of(2020, 2, 29);
    for (EventObject event :
        List.of(
            new PetRegisteredV1(ownerId, petId, "Max", born, petTypeId),
            new PetDetailsChangedV1(ownerId, petId, "Sam", born, petTypeId))) {
      assertRejectsBlank(event, "name");
      Fact fact = Fact.buildFrom(event).build();
      Schema schema = schemaFor(fact);
      var payload = new JSONObject(fact.jsonPayload());
      assertThat(payload.getString("petTypeId")).isEqualTo(petTypeId.toString());
      payload.put("petTypeId", "dog");
      assertThatThrownBy(() -> schema.validate(payload)).isInstanceOf(ValidationException.class);
      payload.remove("petTypeId");
      assertThatThrownBy(() -> schema.validate(payload)).isInstanceOf(ValidationException.class);
    }
  }

  @Test
  void vetSchemasRejectBlankNames() throws IOException {
    UUID vetId = UUID.randomUUID();
    assertRejectsBlank(new VetRegisteredV1(vetId, "Samira", "Lee"), "firstName", "lastName");
    assertRejectsBlank(new VetRenamedV1(vetId, "Samira", "Li"), "firstName", "lastName");
  }

  @Test
  void visitSchemasRejectBlankDescriptions() throws IOException {
    UUID visitId = UUID.randomUUID();
    LocalDate date = LocalDate.of(2023, 5, 1);
    assertRejectsBlank(new VisitBookedV1(ownerId, petId, visitId, date, "Checkup"), "description");
    assertRejectsBlank(
        new VisitDescriptionChangedV1(ownerId, petId, visitId, "Checkup\nand vaccines"),
        "description");
  }

  @Test
  void catalogSchemasRejectBlankNames() throws IOException {
    UUID specialtyId = UUID.randomUUID();
    assertRejectsBlank(new PetTypeAddedV1(petTypeId, "dog"), "name");
    assertRejectsBlank(new PetTypeRenamedV1(petTypeId, "canine"), "name");
    assertRejectsBlank(new SpecialtyAddedV1(specialtyId, "surgery"), "name");
    assertRejectsBlank(new SpecialtyRenamedV1(specialtyId, "dental surgery"), "name");
  }

  @Test
  void userCreationRecordsOnlyTheIdAndANonBlankUsername() throws IOException {
    UUID id = UUID.randomUUID();
    var event = new UserCreatedV1(id, "jo");
    var payload = new JSONObject(assertEvent(event, "UserCreated", id));
    assertThat(payload.keySet()).containsExactlyInAnyOrder("userId", "username");
    assertRejectsBlank(event, "username");
  }

  private void assertRejectsBlank(EventObject event, String... fields) throws IOException {
    Fact fact = Fact.buildFrom(event).build();
    Schema schema = schemaFor(fact);
    var valid = new JSONObject(fact.jsonPayload());
    schema.validate(valid);

    for (String field : fields) {
      assertThat(valid.has(field)).as("%s.%s", fact.type(), field).isTrue();
      for (String blank : List.of("", "   ", "\t\n", "\u2003")) {
        var invalid = new JSONObject(fact.jsonPayload()).put(field, blank);
        assertThatThrownBy(() -> schema.validate(invalid))
            .as("%s.%s must reject %s", fact.type(), field, JSONObject.quote(blank))
            .isInstanceOf(ValidationException.class);
      }
    }
  }

  private Schema schemaFor(Fact fact) throws IOException {
    String path =
        "schema-registry/%s/%s/%d/schema.json".formatted(fact.ns(), fact.type(), fact.version());
    String schema = new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    return SchemaLoader.load(new JSONObject(schema));
  }

  private String assertEvent(EventObject event, String type, UUID... aggregateIds)
      throws IOException {
    Fact fact = Fact.buildFrom(event).build();
    assertThat(fact.ns()).isEqualTo("petclinic");
    assertThat(fact.type()).isEqualTo(type);
    assertThat(fact.version()).isEqualTo(1);
    assertThat(fact.aggIds()).containsExactlyInAnyOrder(aggregateIds);

    schemaFor(fact).validate(new JSONObject(fact.jsonPayload()));

    var serializer = new DefaultEventSerializer(new ObjectMapper());
    assertThat(serializer.deserialize(event.getClass(), fact.jsonPayload())).isEqualTo(event);
    return fact.jsonPayload();
  }
}
