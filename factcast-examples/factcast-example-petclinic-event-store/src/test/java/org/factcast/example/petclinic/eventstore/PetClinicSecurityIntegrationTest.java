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

import io.grpc.ClientInterceptor;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.factcast.core.Fact;
import org.factcast.core.FactCast;
import org.factcast.core.FactValidationException;
import org.factcast.core.spec.FactSpec;
import org.factcast.core.store.FactStore;
import org.factcast.core.subscription.SubscriptionRequest;
import org.factcast.grpc.api.conv.ProtoConverter;
import org.factcast.grpc.api.gen.RemoteFactStoreGrpc;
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
class PetClinicSecurityIntegrationTest {
  private final ProtoConverter converter = new ProtoConverter();
  private final String password = UUID.randomUUID().toString();
  private ConfigurableApplicationContext server;
  private final List<Fact> startupFacts = new ArrayList<>();

  @BeforeAll
  void startServer() {
    server =
        SpringApplication.run(
            PetClinicEventStore.class,
            "--spring.grpc.server.port=0",
            "--factcast.access.secrets.petclinic=" + password);
    // Capture startup data before the authentication test publishes its own visit.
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

  @Test
  void seedsAnEmptyStoreOnlyOnce() throws Exception {
    var counts =
        startupFacts.stream().collect(Collectors.groupingBy(Fact::type, Collectors.counting()));
    assertThat(startupFacts).hasSize(50);
    assertThat(counts)
        .hasSize(14)
        .containsEntry("OwnerRegistered", 3L)
        .containsEntry("PetRegistered", 5L)
        .containsEntry("VetRegistered", 3L)
        .containsEntry("VisitBooked", 12L)
        .containsEntry("VisitCompleted", 6L)
        .containsEntry("VisitCancelled", 2L);
    assertThat(counts.values()).allMatch(count -> count >= 2);

    var store = server.getBean(FactStore.class);
    long before = store.latestSerial();
    server.getBean(TestData.class).run();
    assertThat(store.latestSerial()).isEqualTo(before);
  }

  @Test
  void registersAllPetClinicEvents() {
    var registry = server.getBean(SchemaRegistry.class);
    assertThat(registry.enumerateTypes("petclinic"))
        .contains(
            "OwnerRegistered",
            "OwnerDetailsChanged",
            "PetRegistered",
            "PetDetailsChanged",
            "PetOwnershipTransferred",
            "PetDeceased",
            "PetTypeAdded",
            "VetRegistered",
            "SpecialtyAdded",
            "SpecialtyAssignedToVet",
            "VisitBooked",
            "VisitCancelled",
            "VisitRescheduled",
            "VisitCompleted",
            "OwnerDeleted",
            "PetDeleted",
            "VisitDeleted",
            "VisitDetailsChanged",
            "PetTypeRenamed",
            "PetTypeDeleted",
            "SpecialtyRenamed",
            "SpecialtyDeleted",
            "VetDetailsChanged",
            "VetDeleted",
            "UserCreated");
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

  @Test
  void requiresCredentialsAndRestrictsAccessToPetClinic() {
    int port = server.getBean(GrpcServerLifecycle.class).getPort();
    var channel = ManagedChannelBuilder.forAddress("127.0.0.1", port).usePlaintext().build();
    try {
      var stub =
          RemoteFactStoreGrpc.newBlockingStub(channel).withDeadlineAfter(15, TimeUnit.SECONDS);
      var clinic = converter.toProto("petclinic");
      assertDenied(Status.Code.UNAUTHENTICATED, () -> stub.enumerateTypes(clinic));
      assertDenied(
          Status.Code.UNAUTHENTICATED,
          () -> stub.withInterceptors(credentials("wrong")).enumerateTypes(clinic));

      var client = stub.withInterceptors(credentials(password));
      client.publish(converter.toProto(List.of(visitBooked("petclinic"))));
      assertThat(converter.fromProto(client.enumerateTypes(clinic))).contains("VisitBooked");

      assertDenied(
          Status.Code.PERMISSION_DENIED, () -> client.enumerateTypes(converter.toProto("other")));
      assertDenied(
          Status.Code.PERMISSION_DENIED,
          () -> client.publish(converter.toProto(List.of(visitBooked("other")))));
    } finally {
      channel.shutdownNow();
    }
  }

  private static Fact visitBooked(String namespace) {
    UUID ownerId = UUID.randomUUID();
    UUID petId = UUID.randomUUID();
    UUID visitId = UUID.randomUUID();
    return Fact.builder()
        .ns(namespace)
        .type("VisitBooked")
        .version(1)
        .aggId(ownerId)
        .aggId(petId)
        .aggId(visitId)
        .build(
            """
            {"ownerId":"%s","petId":"%s","visitId":"%s",
             "visitDate":"2027-05-01","description":"Checkup"}
            """
                .formatted(ownerId, petId, visitId));
  }

  private static ClientInterceptor credentials(String password) {
    var headers = new Metadata();
    headers.put(
        Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER),
        "Basic " + HttpHeaders.encodeBasicAuth("petclinic", password, StandardCharsets.UTF_8));
    return MetadataUtils.newAttachHeadersInterceptor(headers);
  }

  private static void assertDenied(Status.Code expected, Runnable call) {
    assertThatExceptionOfType(StatusRuntimeException.class)
        .isThrownBy(call::run)
        .satisfies(e -> assertThat(e.getStatus().getCode()).isEqualTo(expected));
  }
}
