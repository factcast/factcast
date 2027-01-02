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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.grpc.ClientInterceptor;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.factcast.core.Fact;
import org.factcast.core.FactCast;
import org.factcast.core.FactValidationException;
import org.factcast.core.spec.FactSpec;
import org.factcast.core.store.FactStore;
import org.factcast.core.subscription.SubscriptionRequest;
import org.factcast.core.util.FactCastJson;
import org.factcast.example.petclinic.events.PetDetailsChangedV1;
import org.factcast.example.petclinic.events.PetRegisteredV1;
import org.factcast.example.petclinic.events.VetRegisteredV1;
import org.factcast.example.petclinic.events.VisitBookedV1;
import org.factcast.grpc.api.conv.ProtoConverter;
import org.factcast.grpc.api.gen.RemoteFactStoreGrpc;
import org.factcast.server.security.auth.FactCastSecretProperties;
import org.factcast.server.ui.plugins.JsonViewPluginService;
import org.factcast.store.registry.SchemaRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.grpc.server.lifecycle.GrpcServerLifecycle;
import org.springframework.http.HttpHeaders;

@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PetClinicEventStoreIntegrationTest {
  private final ProtoConverter converter = new ProtoConverter();
  private final String password = UUID.randomUUID().toString();
  private ConfigurableApplicationContext server;
  private final List<Fact> startupFacts = new ArrayList<>();

  @BeforeAll
  void startServer() {
    server =
        SpringApplication.run(
            PetClinicEventStore.class,
            "--server.port=0",
            "--spring.grpc.server.port=0",
            "--factcast.access.secrets.petclinic=" + password);
    // Capture startup data before the authentication test registers another vet.
    server
        .getBean(FactCast.class)
        .subscribe(
            SubscriptionRequest.catchup(FactSpec.ns("petclinic")).fromScratch(), startupFacts::add)
        .awaitComplete();
  }

  @AfterAll
  void stopServer() {
    server.close();
  }

  // Startup data

  @Test
  void seedsAnEmptyStoreOnlyOnce() throws Exception {
    assertThat(startupFacts).isNotEmpty();
    var store = server.getBean(FactStore.class);
    long before = store.latestSerial();
    server.getBean(TestData.class).run();
    assertThat(store.latestSerial()).isEqualTo(before);
  }

  @Test
  void seedsExamplesOfEveryRegisteredEventType() {
    var counts =
        startupFacts.stream().collect(Collectors.groupingBy(Fact::type, Collectors.counting()));
    assertThat(counts.keySet())
        .containsExactlyInAnyOrderElementsOf(
            server.getBean(SchemaRegistry.class).enumerateTypes("petclinic"));
    counts.forEach((type, count) -> assertThat(count).as(type).isGreaterThanOrEqualTo(2L));
  }

  @Test
  void seededClinicRetainsItsRecordsAfterDeletions() throws IOException {
    assertThat(activeIds("ownerId", "OwnerRegistered", "OwnerDeleted")).hasSize(3);
    assertThat(activeIds("petId", "PetRegistered", "PetDeleted")).hasSize(5);
    assertThat(activeIds("vetId", "VetRegistered", "VetDeleted")).hasSize(3);
    assertThat(activeIds("specialtyId", "SpecialtyAdded", "SpecialtyDeleted")).hasSize(3);
    var visits = activeIds("visitId", "VisitBooked", "VisitDeleted");
    assertThat(visits).hasSize(12);
    assertThat(startupFacts)
        .filteredOn(fact -> fact.aggIds().stream().anyMatch(visits::contains))
        .extracting(Fact::type)
        .contains(
            "VisitCompleted", "VisitCancelled", "VisitRescheduled", "VisitDescriptionChanged");
  }

  private Set<UUID> activeIds(String property, String created, String deleted) throws IOException {
    var mapper = new ObjectMapper();
    var ids = new HashSet<UUID>();
    for (Fact fact : startupFacts) {
      if (!created.equals(fact.type()) && !deleted.equals(fact.type())) continue;
      // The aggregate IDs also include related records. Read the ID for the role under test.
      UUID id = UUID.fromString(mapper.readTree(fact.jsonPayload()).required(property).asText());
      if (created.equals(fact.type())) {
        assertThat(ids.add(id)).as("%s for %s", created, id).isTrue();
      } else {
        assertThat(ids.remove(id)).as("%s for %s", deleted, id).isTrue();
      }
    }
    return ids;
  }

  @Test
  void seededPetsReferenceTypesFromTheCatalog() {
    var typeIds = new HashSet<UUID>();
    for (Fact fact : startupFacts) {
      switch (fact.type()) {
        case "PetTypeAdded" -> typeIds.addAll(fact.aggIds());
        case "PetTypeDeleted" -> typeIds.removeAll(fact.aggIds());
        case "PetRegistered", "PetDetailsChanged" ->
            assertThat(fact.aggIds()).filteredOn(typeIds::contains).hasSize(1);
      }
    }
    assertThat(typeIds).hasSize(3);
  }

  // Server UI

  @Test
  void annotatesHistoricalVisitsEvenForDeletedPets() {
    var visit =
        startupFacts.stream()
            .filter(fact -> "VisitBooked".equals(fact.type()))
            .filter(fact -> fact.jsonPayload().contains("Beak exam"))
            .findFirst()
            .orElseThrow();

    await().untilAsserted(() -> assertThat(petNameAnnotation(visit)).isEqualTo("Sunny"));
  }

  @Test
  void updatesThePetIdAnnotationWithoutChangingTheVisitPayload() {
    var ownerId = UUID.randomUUID();
    var petId = UUID.randomUUID();
    var typeId = UUID.randomUUID();
    var birthDate = LocalDate.of(2020, 1, 1);
    var visit =
        Fact.buildFrom(
                new VisitBookedV1(ownerId, petId, UUID.randomUUID(), LocalDate.now(), "Checkup"))
            .build();
    var fc = server.getBean(FactCast.class);
    assertThat(petNameAnnotation(visit)).isNull();

    fc.publish(
        Fact.buildFrom(new PetRegisteredV1(ownerId, petId, "Max", birthDate, typeId)).build());
    await().untilAsserted(() -> assertThat(petNameAnnotation(visit)).isEqualTo("Max"));

    fc.publish(
        Fact.buildFrom(new PetDetailsChangedV1(ownerId, petId, "Maxi", birthDate, typeId)).build());
    await().untilAsserted(() -> assertThat(petNameAnnotation(visit)).isEqualTo("Maxi"));
    var entry = server.getBean(JsonViewPluginService.class).process(visit);
    assertThat(entry.fact().get("payload"))
        .isEqualTo(FactCastJson.toObjectNode(visit.jsonPayload()));
  }

  private String petNameAnnotation(Fact fact) {
    var entries = server.getBean(JsonViewPluginService.class).process(List.of(fact));
    return FactCastJson.toObjectNode(entries.meta())
        .path("annotations")
        .path("$.[0].payload.$.petId")
        .path(0)
        .textValue();
  }

  // Schema registry and validation

  @Test
  void registersAllPetClinicEvents() {
    var registry = server.getBean(SchemaRegistry.class);
    assertThat(registry.enumerateTypes("petclinic"))
        .containsExactlyInAnyOrder(
            "OwnerRegistered",
            "OwnerDetailsChanged",
            "PetRegistered",
            "PetDetailsChanged",
            "PetOwnershipTransferred",
            "PetDeceased",
            "PetTypeAdded",
            "VetRegistered",
            "VetRenamed",
            "SpecialtyAdded",
            "SpecialtyAssignedToVet",
            "SpecialtyRemovedFromVet",
            "VisitBooked",
            "VisitCancelled",
            "VisitRescheduled",
            "VisitCompleted",
            "OwnerDeleted",
            "PetDeleted",
            "VisitDeleted",
            "VisitDescriptionChanged",
            "PetTypeRenamed",
            "PetTypeDeleted",
            "SpecialtyRenamed",
            "SpecialtyDeleted",
            "VetDeleted",
            "UserCreated");
  }

  @Test
  void rejectsBlankPetNamesFromPublishersThatBypassTheApplication() {
    var store = server.getBean(FactStore.class);
    var registration =
        new PetRegisteredV1(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "  ",
            LocalDate.of(2020, 1, 1),
            UUID.randomUUID());
    var fact = Fact.buildFrom(registration).build();

    assertThatExceptionOfType(FactValidationException.class)
        .isThrownBy(() -> store.publish(List.of(fact)))
        .withMessageContaining("name");
  }

  @Test
  void rejectsInvalidPayloadsAndUnknownVersions() {
    var store = server.getBean(FactStore.class);
    var incomplete = Fact.builder().ns("petclinic").type("VisitBooked").version(1).build("{}");
    var unknown = Fact.builder().ns("petclinic").type("VisitBooked").version(2).build("{}");

    assertThatExceptionOfType(FactValidationException.class)
        .isThrownBy(() -> store.publish(List.of(incomplete)))
        .withMessageContaining("visitDate");
    assertThatExceptionOfType(FactValidationException.class)
        .isThrownBy(() -> store.publish(List.of(unknown)))
        .withMessageContaining("missing");
  }

  // Authentication and authorization

  @Test
  void requiresCredentialsAndRestrictsAccessToPetClinic() throws IOException {
    int port = server.getBean(GrpcServerLifecycle.class).getPort();
    var channel = ManagedChannelBuilder.forAddress("127.0.0.1", port).usePlaintext().build();
    try {
      var stub =
          RemoteFactStoreGrpc.newBlockingStub(channel).withDeadlineAfter(15, TimeUnit.SECONDS);
      var clinic = converter.toProto("petclinic");
      assertDenied(Status.Code.UNAUTHENTICATED, () -> stub.enumerateTypes(clinic));
      assertDenied(
          Status.Code.UNAUTHENTICATED,
          () -> stub.withInterceptors(credentials("petclinic", "wrong")).enumerateTypes(clinic));

      var client = stub.withInterceptors(credentials("petclinic", password));
      var registration =
          VetRegisteredV1.builder()
              .vetId(UUID.randomUUID())
              .firstName("Sam")
              .lastName("Hill")
              .build();
      var published = Fact.buildFrom(registration).build();
      client.publish(converter.toProto(List.of(published)));

      var stored =
          converter.fromProto(client.fetchById(converter.toProto(published.id()))).orElseThrow();
      assertThat(stored.id()).isEqualTo(published.id());
      assertThat(stored.ns()).isEqualTo("petclinic");
      assertThat(stored.type()).isEqualTo("VetRegistered");
      assertThat(new ObjectMapper().readValue(stored.jsonPayload(), VetRegisteredV1.class))
          .isEqualTo(registration);
      assertThat(converter.fromProto(client.enumerateTypes(clinic))).contains("VetRegistered");

      var other = Fact.buildFrom(registration).ns("other").build();
      assertDenied(
          Status.Code.PERMISSION_DENIED, () -> client.enumerateTypes(converter.toProto("other")));
      assertDenied(
          Status.Code.PERMISSION_DENIED, () -> client.publish(converter.toProto(List.of(other))));
    } finally {
      channel.shutdownNow();
    }
  }

  @Test
  void demoViewerCanOnlyReadClinicFacts() {
    var viewerPassword = server.getBean(FactCastSecretProperties.class).getSecrets().get("viewer");
    assertThat(viewerPassword).isNotBlank().isNotEqualTo(password);
    int port = server.getBean(GrpcServerLifecycle.class).getPort();
    var channel = ManagedChannelBuilder.forAddress("127.0.0.1", port).usePlaintext().build();
    try {
      var viewer =
          RemoteFactStoreGrpc.newBlockingStub(channel)
              .withDeadlineAfter(15, TimeUnit.SECONDS)
              .withInterceptors(credentials("viewer", viewerPassword));
      assertThat(converter.fromProto(viewer.enumerateTypes(converter.toProto("petclinic"))))
          .contains("VisitRescheduled");
      assertDenied(
          Status.Code.PERMISSION_DENIED, () -> viewer.enumerateTypes(converter.toProto("other")));
      var vet = Fact.buildFrom(new VetRegisteredV1(UUID.randomUUID(), "Sam", "Hill")).build();
      assertDenied(
          Status.Code.PERMISSION_DENIED, () -> viewer.publish(converter.toProto(List.of(vet))));
    } finally {
      channel.shutdownNow();
    }
  }

  private static ClientInterceptor credentials(String username, String password) {
    var headers = new Metadata();
    headers.put(
        Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER),
        "Basic " + HttpHeaders.encodeBasicAuth(username, password, StandardCharsets.UTF_8));
    return MetadataUtils.newAttachHeadersInterceptor(headers);
  }

  private static void assertDenied(Status.Code expected, Runnable call) {
    assertThatExceptionOfType(StatusRuntimeException.class)
        .isThrownBy(call::run)
        .satisfies(e -> assertThat(e.getStatus().getCode()).isEqualTo(expected));
  }
}
