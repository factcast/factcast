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
package org.factcast.server.grpc;

import static eu.prismacapacity.cryptoshred.core.CryptoAlgorithm.AES_CBC;
import static eu.prismacapacity.cryptoshred.core.keys.CryptoKeySize.BIT_256;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.prismacapacity.cryptoshred.cloud.aws.DynamoDBCryptoKeyRepository;
import eu.prismacapacity.cryptoshred.core.CryptoInitializationVector;
import eu.prismacapacity.cryptoshred.core.CryptoModule;
import eu.prismacapacity.cryptoshred.core.CryptoSubjectId;
import eu.prismacapacity.cryptoshred.core.JDKCryptoEngine;
import eu.prismacapacity.cryptoshred.core.metrics.CryptoMetrics;
import io.grpc.Status;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.core.store.FactStore;
import org.factcast.core.store.ReadOnlyKeyStoreException;
import org.factcast.factus.shred.CryptoContainer;
import org.factcast.factus.shred.CryptoKeyRepository;
import org.factcast.factus.shred.keys.dynamo.DynamoCryptoKeyStoreAutoConfiguration;
import org.factcast.factus.shred.spring.boot.autoconfiguration.CryptoShredAutoConfiguration;
import org.factcast.factus.shred.spring.boot.autoconfiguration.GrpcCryptoKeyRepositoryAutoConfiguration;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKeySize;
import org.factcast.store.internal.PgCryptoKeyStoreAutoConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClientBuilder;
import software.amazon.awssdk.services.dynamodb.model.*;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
@Import(DynamoCryptoKeyGrpcITest.DynamoConfig.class)
@TestPropertySource(
    properties = {
      "factcast.factus.cryptoshred.cloud.aws.dynamo.tablename=legacy-keys",
      "factcast.store.key-database.url=jdbc:postgresql://localhost:1/unused"
    })
class DynamoCryptoKeyGrpcITest extends AbstractCryptoKeyGrpcTest {
  private static final String TABLE = "legacy-keys";
  private static final String LEGACY_IV = "test-fixture-iv";

  @Container
  static final GenericContainer<?> dynamo =
      new GenericContainer<>("amazon/dynamodb-local:2.2.1").withExposedPorts(8000);

  private final UUID owner = UUID.randomUUID();
  private final CryptoKeyId keyId = new CryptoKeyId(owner, "AES", 256);
  private final CryptoSubjectId subject = CryptoSubjectId.of(owner);
  private FactStore remote;

  @BeforeEach
  void connectPublisher() {
    remote = client("publisher", "test-only");
  }

  private ApplicationContextRunner clientContext() {
    return new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                GrpcCryptoKeyRepositoryAutoConfiguration.class, CryptoShredAutoConfiguration.class))
        .withPropertyValues("factcast.factus.cryptoshred.grpc.enabled=true")
        .withBean(FactStore.class, () -> remote);
  }

  @ParameterizedTest
  @ValueSource(strings = {"cryptoshred.initVector", "factcast.factus.cryptoshred.legacyInitVector"})
  void clientReplaysLegacyPayloadWithItsOwnIvAndKeysFromGrpc(String ivProperty) throws Exception {
    try (var direct = dynamoClient().build()) {
      var writer = legacyMapper(direct);
      var email = "alice@example.org";
      var legacy = new eu.prismacapacity.cryptoshred.core.CryptoContainer<>(email, subject);
      var json = writer.writeValueAsString(legacy);
      assertThat(writer.readTree(json).properties())
          .extracting(Map.Entry::getKey)
          .containsExactlyInAnyOrder("id", "algo", "ksize", "enc");

      // Only the client reads the payload. Its key store talks to the server over gRPC.
      clientContext()
          .withPropertyValues(
              ivProperty + "=" + LEGACY_IV, "factcast.factus.cryptoshred.useRandomInitVector=true")
          .run(
              client -> {
                var reader = client.getBean(ObjectMapper.class);
                var type = new TypeReference<CryptoContainer<String>>() {};
                var replayed = reader.readValue(json, type);
                assertThat(replayed.get()).isEqualTo(email);
                var rewritten = reader.readTree(reader.writeValueAsBytes(replayed));
                assertThat(rewritten.required("iv").binaryValue())
                    .hasSize(16)
                    .isNotEqualTo(CryptoInitializationVector.of(LEGACY_IV).getBytes());

                // A cached legacy value must retain its IV-less envelope after shredding.
                var key = Map.of("subjectId", AttributeValue.fromS(owner.toString()));
                direct.deleteItem(r -> r.tableName(TABLE).key(key));
                var original = reader.readTree(json);
                assertThat(reader.readTree(reader.writeValueAsBytes(replayed))).isEqualTo(original);
                assertThat(remote.findKeyFor(keyId)).isEmpty();

                // A subsequent publication for the same owner uses a different key.
                remote.getOrCreateKeyFor(keyId);
                assertThat(reader.readTree(reader.writeValueAsBytes(replayed))).isEqualTo(original);
              });
    }
  }

  @Test
  void malformedKeysReportDataLossAndRemainUntouched() {
    try (var direct = dynamoClient().build()) {
      var key = Map.of("subjectId", AttributeValue.fromS(owner.toString()));
      for (var attribute :
          List.of(
              AttributeValue.fromS("invalid"),
              AttributeValue.fromB(SdkBytes.fromByteArray(new byte[0])))) {
        var item = Map.of("subjectId", key.get("subjectId"), "AES256", attribute);
        direct.putItem(r -> r.tableName(TABLE).item(item));

        assertStatus(Status.Code.DATA_LOSS, () -> remote.findKeyFor(keyId));
        assertStatus(Status.Code.DATA_LOSS, () -> remote.getOrCreateKeyFor(keyId));
        assertThat(direct.getItem(r -> r.tableName(TABLE).key(key).consistentRead(true)).item())
            .isEqualTo(item);
      }
    }
  }

  @Test
  void legacyReaderReplaysDefaultFactCastPayloadBeforeAndAfterKeyDeletion() {
    try (var direct = dynamoClient().build()) {
      var legacy = legacyMapper(direct);
      var legacyType =
          new TypeReference<eu.prismacapacity.cryptoshred.core.CryptoContainer<String>>() {};
      var factCastType = new TypeReference<CryptoContainer<String>>() {};
      var email = "alice@example.org";

      // Leave the IV mode at its migration default. CryptoShred 3.0.1 ignores the stored IV.
      clientContext()
          .withPropertyValues("factcast.factus.cryptoshred.legacyInitVector=" + LEGACY_IV)
          .run(
              client -> {
                var factCast = client.getBean(ObjectMapper.class);
                var value =
                    new CryptoContainer<>(
                        email, org.factcast.factus.shred.CryptoSubjectId.of(owner));
                assertThat(remote.findKeyFor(keyId)).isEmpty();
                var json = factCast.writeValueAsString(value);
                assertThat(json).doesNotContain(email);
                assertThat(factCast.readTree(json).required("iv").binaryValue())
                    .containsExactly(CryptoInitializationVector.of(LEGACY_IV).getBytes());
                assertThat(remote.findKeyFor(keyId)).isPresent();
                assertThat(legacy.readValue(json, legacyType).get()).isEqualTo(email);
                assertThat(factCast.readValue(json, factCastType).get()).isEqualTo(email);

                var key = Map.of("subjectId", AttributeValue.fromS(owner.toString()));
                direct.deleteItem(r -> r.tableName(TABLE).key(key));

                // Deserialize again because decrypted containers cache their plaintext.
                assertThat(legacy.readValue(json, legacyType).isPresent()).isFalse();
                assertThat(factCast.readValue(json, factCastType).isPresent()).isFalse();
                assertThat(remote.findKeyFor(keyId)).isEmpty();
              });
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "cryptoshred.useRandomInitVector",
        "factcast.factus.cryptoshred.useRandomInitVector"
      })
  void randomIvNeedsNoConfiguredIvOnEitherSide(String randomProperty) {
    clientContext()
        .withPropertyValues(randomProperty + "=true")
        .run(
            client -> {
              var mapper = client.getBean(ObjectMapper.class);
              var value =
                  new CryptoContainer<>(
                      "alice@example.org", org.factcast.factus.shred.CryptoSubjectId.of(owner));
              var first = mapper.writeValueAsString(value);
              var second = mapper.writeValueAsString(value);
              var tree = mapper.readTree(first);
              assertThat(tree.required("iv").binaryValue()).hasSize(16);
              assertThat(tree.required("iv")).isNotEqualTo(mapper.readTree(second).required("iv"));
              var type = new TypeReference<CryptoContainer<String>>() {};
              assertThat(mapper.readValue(first, type).get()).isEqualTo(value.get());
              assertThat(remote.findKeyFor(keyId)).isPresent();
            });
  }

  @Test
  void grpcReadsLegacyKeyAndObservesDeletion() {
    try (var direct = dynamoClient().build()) {
      var legacy = legacyRepository(direct);
      byte[] original = legacy.getOrCreateKeyFor(subject, AES_CBC, BIT_256).getBytes();
      assertThat(remote.findKeyFor(keyId).orElseThrow()).containsExactly(original);
      assertThat(remote.getOrCreateKeyFor(keyId)).containsExactly(original);

      var key = Map.of("subjectId", AttributeValue.fromS(owner.toString()));
      direct.deleteItem(r -> r.tableName(TABLE).key(key));
      assertThat(remote.findKeyFor(keyId)).isEmpty();
      assertThat(legacy.findKeyFor(subject, AES_CBC, BIT_256)).isEmpty();
      assertThat(direct.getItem(r -> r.tableName(TABLE).key(key).consistentRead(true)).item())
          .isEmpty();
    }
  }

  @Test
  void readOnlyEmbeddedClientCanReuseButCannotRecreateADeletedDynamoKey() {
    byte[] existing = remote.getOrCreateKeyFor(keyId);
    new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                DynamoCryptoKeyStoreAutoConfiguration.class,
                PgCryptoKeyStoreAutoConfiguration.class,
                CryptoShredAutoConfiguration.class))
        .withPropertyValues(
            "factcast.store.read-only-mode-enabled=true",
            "factcast.factus.cryptoshred.cloud.aws.dynamo.tablename=" + TABLE,
            "factcast.factus.cryptoshred.useRandomInitVector=true")
        .withBean(DynamoDbClient.class, () -> dynamoClient().build())
        .run(
            context -> {
              var reader = context.getBean(CryptoKeyStore.class);
              assertThat(reader.findKeyFor(keyId)).hasValue(existing);
              assertThat(reader.getOrCreateKeyFor(keyId)).containsExactly(existing);

              var key = Map.of("subjectId", AttributeValue.fromS(owner.toString()));
              context.getBean(DynamoDbClient.class).deleteItem(r -> r.tableName(TABLE).key(key));
              assertThat(reader.findKeyFor(keyId)).isEmpty();
              var repository = context.getBean(CryptoKeyRepository.class);
              var id = org.factcast.factus.shred.CryptoSubjectId.of(owner);
              assertThatThrownBy(
                      () ->
                          repository.getOrCreateKeyFor(
                              id, CryptoAlgorithm.AES_CBC, CryptoKeySize.BIT_256))
                  .isInstanceOf(ReadOnlyKeyStoreException.class)
                  .hasMessageContaining("read-only");
              assertThat(remote.findKeyFor(keyId)).isEmpty();
            });
  }

  @Test
  void legacyReadsKeyCreatedOverGrpc() {
    try (var direct = dynamoClient().build()) {
      var legacy = legacyRepository(direct);
      assertThat(legacy.findKeyFor(subject, AES_CBC, BIT_256)).isEmpty();
      byte[] created = remote.getOrCreateKeyFor(keyId);
      assertThat(created).hasSize(32);
      assertThat(legacy.findKeyFor(subject, AES_CBC, BIT_256).orElseThrow().getBytes())
          .containsExactly(created);
    }
  }

  @Test
  void concurrentLegacyAndGrpcCreationReturnTheSamePersistedKey() throws Exception {
    // Let gRPC win after the legacy read missed, forcing the legacy conditional write to conflict.
    var ready = new CountDownLatch(1);
    var resume = new CountDownLatch(1);
    var pauseLegacyWrite =
        new ExecutionInterceptor() {
          @Override
          public void beforeExecution(
              Context.BeforeExecution context, ExecutionAttributes attributes) {
            if (context.request() instanceof UpdateItemRequest) {
              ready.countDown();
              try {
                if (!resume.await(20, TimeUnit.SECONDS)) {
                  throw new AssertionError("Timed out waiting for gRPC key creation");
                }
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
              }
            }
          }
        };
    try (var direct =
            dynamoClient()
                .overrideConfiguration(c -> c.addExecutionInterceptor(pauseLegacyWrite))
                .build();
        var worker = Executors.newSingleThreadExecutor()) {
      var legacy = legacyRepository(direct);
      var pending = worker.submit(() -> legacy.getOrCreateKeyFor(subject, AES_CBC, BIT_256));
      byte[] winner;
      try {
        assertThat(ready.await(20, TimeUnit.SECONDS)).isTrue();
        winner = remote.getOrCreateKeyFor(keyId);
      } finally {
        resume.countDown();
      }
      assertThat(pending.get(20, TimeUnit.SECONDS).getBytes()).containsExactly(winner);
      assertThat(legacy.findKeyFor(subject, AES_CBC, BIT_256).orElseThrow().getBytes())
          .containsExactly(winner);
      assertThat(remote.findKeyFor(keyId).orElseThrow()).containsExactly(winner);
    }
  }

  private static ObjectMapper legacyMapper(DynamoDbClient direct) {
    return new ObjectMapper()
        .registerModule(new CryptoModule(legacyEngine(), legacyRepository(direct)));
  }

  private static JDKCryptoEngine legacyEngine() {
    return new JDKCryptoEngine(CryptoInitializationVector.of(LEGACY_IV));
  }

  private static DynamoDBCryptoKeyRepository legacyRepository(DynamoDbClient client) {
    return new DynamoDBCryptoKeyRepository(legacyEngine(), client, new CryptoMetrics.NOP(), TABLE);
  }

  private static DynamoDbClientBuilder dynamoClient() {
    return DynamoDbClient.builder()
        .endpointOverride(
            URI.create("http://" + dynamo.getHost() + ":" + dynamo.getMappedPort(8000)))
        .region(Region.EU_CENTRAL_1)
        .credentialsProvider(
            StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local")));
  }

  @TestConfiguration(proxyBeanMethods = false)
  @ImportAutoConfiguration({
    PgCryptoKeyStoreAutoConfiguration.class,
    DynamoCryptoKeyStoreAutoConfiguration.class
  })
  static class DynamoConfig {
    @Bean
    DynamoDbClient dynamoDbClient() {
      var client = dynamoClient().build();
      client.createTable(
          r ->
              r.tableName(TABLE)
                  .keySchema(k -> k.attributeName("subjectId").keyType(KeyType.HASH))
                  .attributeDefinitions(
                      a -> a.attributeName("subjectId").attributeType(ScalarAttributeType.S))
                  .billingMode(BillingMode.PAY_PER_REQUEST));
      try (var waiter = client.waiter()) {
        waiter.waitUntilTableExists(r -> r.tableName(TABLE));
      }
      return client;
    }
  }
}
