/*
 * Copyright © 2017-2023 factcast.org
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
package org.factcast.factus.shred.keys.dynamo;

import static org.assertj.core.api.Assertions.assertThat;

import eu.prismacapacity.cryptoshred.cloud.aws.DynamoDBCryptoKeyRepository;
import eu.prismacapacity.cryptoshred.core.CryptoSubjectId;
import eu.prismacapacity.cryptoshred.core.keys.CryptoKeySize;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.shred.keys.JDKCryptoKeyGenerator;
import org.factcast.shred.metrics.CryptoMetrics;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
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
import software.amazon.awssdk.services.dynamodb.*;
import software.amazon.awssdk.services.dynamodb.model.*;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class DynamoKeyCompatibilityITest {
  private static final String TABLE = "existing-cryptoshred-keys";
  private static final String ALGORITHM = "AES";
  private static final int BITS = 256;

  @Container
  static final GenericContainer<?> dynamo =
      new GenericContainer<>("amazon/dynamodb-local:2.2.1").withExposedPorts(8000);

  private static DynamoDbClient client;
  private final UUID subject = UUID.randomUUID();
  private final CryptoKeyId keyId = new CryptoKeyId(subject, ALGORITHM, BITS);

  @BeforeAll
  static void createLegacyTable() {
    client = clientBuilder().build();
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
  }

  @AfterAll
  static void closeClient() {
    if (client != null) client.close();
  }

  @EnableAutoConfiguration
  static class Server {}

  @Test
  void recordsKeyMetricsWithoutTheClientStarter() {
    try (var context = new AnnotationConfigApplicationContext()) {
      context
          .getEnvironment()
          .getPropertySources()
          .addFirst(
              new MapPropertySource(
                  "test", Map.of("factcast.factus.cryptoshred.cloud.aws.dynamo.tablename", TABLE)));
      context.registerBean(DynamoDbClient.class, () -> clientBuilder().build());
      context.registerBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new);
      context.register(Server.class);
      context.refresh();

      var keys = context.getBean(CryptoKeyStore.class);
      var registry = context.getBean(SimpleMeterRegistry.class);
      byte[] created = keys.getOrCreateKeyFor(keyId);
      assertThat(keys.findKeyFor(keyId)).hasValue(created);

      assertThat(registry.get("cryptoshred.key.lookup").counter().count()).isEqualTo(2);
      assertThat(registry.get("cryptoshred.key.creation").counter().count()).isOne();
      assertThat(registry.get("cryptoshred_find_key").timer().count()).isEqualTo(2);
      assertThat(registry.get("cryptoshred_create_key").timer().count()).isOne();
    }
  }

  @Test
  void bothClientsRecoverHistoricalBinaryKeysAndReadEachOthersWrites() {
    var legacy = legacyStore(client);
    var store = factCastStore(client);
    var legacySubject = CryptoSubjectId.of(subject);
    var legacyAlgorithm = eu.prismacapacity.cryptoshred.core.CryptoAlgorithm.AES_CBC;
    var legacyKeySize = CryptoKeySize.of(128);

    byte[] historical = {
      (byte) 0xff, 0x00, 0x01, (byte) 0x80, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15
    };
    client.putItem(
        r ->
            r.tableName(TABLE)
                .item(
                    Map.of(
                        "subjectId", AttributeValue.fromS(subject.toString()),
                        "AES128", AttributeValue.fromB(SdkBytes.fromByteArray(historical)),
                        "marker", AttributeValue.fromS("keep"))));
    assertThat(store.getOrCreateKeyFor(new CryptoKeyId(subject, ALGORITHM, 128)))
        .containsExactly(historical);
    assertThat(
            legacy
                .findKeyFor(legacySubject, legacyAlgorithm, legacyKeySize)
                .orElseThrow()
                .getBytes())
        .containsExactly(historical);

    byte[] legacyKey =
        legacy.getOrCreateKeyFor(legacySubject, legacyAlgorithm, CryptoKeySize.of(192)).getBytes();
    assertThat(store.findKeyFor(new CryptoKeyId(subject, ALGORITHM, 192)).orElseThrow())
        .containsExactly(legacyKey);

    byte[] nativeKey = store.getOrCreateKeyFor(keyId);
    assertThat(
            legacy
                .getOrCreateKeyFor(legacySubject, legacyAlgorithm, CryptoKeySize.of(BITS))
                .getBytes())
        .containsExactly(nativeKey);
    assertThat(row())
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(
                "subjectId",
                AttributeValue.fromS(subject.toString()),
                "marker",
                AttributeValue.fromS("keep"),
                "AES128",
                AttributeValue.fromB(SdkBytes.fromByteArray(historical)),
                "AES192",
                AttributeValue.fromB(SdkBytes.fromByteArray(legacyKey)),
                "AES256",
                AttributeValue.fromB(SdkBytes.fromByteArray(nativeKey))));

    client.deleteItem(r -> r.tableName(TABLE).key(partitionKey()));
    assertThat(store.findKeyFor(keyId)).isEmpty();
    assertThat(legacy.findKeyFor(legacySubject, legacyAlgorithm, legacyKeySize)).isEmpty();
    assertThat(row()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void bothWritersReturnThePersistedWinnerWhenTheyRace(boolean factCastWritesFirst)
      throws Exception {
    // Pause one SDK client after its read missed. The other writer must win the conditional update.
    var readyToWrite = new CountDownLatch(1);
    var resume = new CountDownLatch(1);
    ExecutionInterceptor pauseBeforeWrite =
        new ExecutionInterceptor() {
          @Override
          public void beforeExecution(
              Context.BeforeExecution context, ExecutionAttributes attributes) {
            if (context.request() instanceof UpdateItemRequest) {
              readyToWrite.countDown();
              try {
                if (!resume.await(20, TimeUnit.SECONDS))
                  throw new AssertionError("Timed out waiting for the winning write");
              } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
              }
            }
          }
        };
    var worker = Executors.newSingleThreadExecutor();
    try (var paused =
        clientBuilder()
            .overrideConfiguration(c -> c.addExecutionInterceptor(pauseBeforeWrite))
            .build()) {
      var pending = worker.submit(() -> getOrCreate(!factCastWritesFirst, paused));
      assertThat(readyToWrite.await(20, TimeUnit.SECONDS)).isTrue();
      byte[] winner = getOrCreate(factCastWritesFirst, client);
      resume.countDown();
      assertThat(pending.get(20, TimeUnit.SECONDS)).containsExactly(winner);
      assertThat(row().get("AES256").b().asByteArray()).containsExactly(winner);
      assertThat(getOrCreate(!factCastWritesFirst, client)).containsExactly(winner);
    } finally {
      resume.countDown();
      worker.shutdownNow();
    }
  }

  private byte[] getOrCreate(boolean useFactCast, DynamoDbClient connection) {
    if (useFactCast) return factCastStore(connection).getOrCreateKeyFor(keyId);
    return legacyStore(connection)
        .getOrCreateKeyFor(
            CryptoSubjectId.of(subject),
            eu.prismacapacity.cryptoshred.core.CryptoAlgorithm.AES_CBC,
            CryptoKeySize.of(BITS))
        .getBytes();
  }

  private Map<String, AttributeValue> partitionKey() {
    return Map.of("subjectId", AttributeValue.fromS(subject.toString()));
  }

  private Map<String, AttributeValue> row() {
    return client.getItem(r -> r.tableName(TABLE).key(partitionKey()).consistentRead(true)).item();
  }

  private static DynamoDBCryptoKeyStore factCastStore(DynamoDbClient connection) {
    return new DynamoDBCryptoKeyStore(
        new JDKCryptoKeyGenerator(), connection, new CryptoMetrics.NOP(), TABLE);
  }

  private static DynamoDBCryptoKeyRepository legacyStore(DynamoDbClient connection) {
    var engine =
        new eu.prismacapacity.cryptoshred.core.JDKCryptoEngine(
            eu.prismacapacity.cryptoshred.core.CryptoInitializationVector.of("test-fixture-iv"));
    return new DynamoDBCryptoKeyRepository(
        engine,
        connection,
        new eu.prismacapacity.cryptoshred.core.metrics.CryptoMetrics.NOP(),
        TABLE);
  }

  private static DynamoDbClientBuilder clientBuilder() {
    return DynamoDbClient.builder()
        .endpointOverride(
            URI.create("http://" + dynamo.getHost() + ":" + dynamo.getMappedPort(8000)))
        .region(Region.EU_CENTRAL_1)
        .credentialsProvider(
            StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local")));
  }
}
