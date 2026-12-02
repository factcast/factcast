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
package org.factcast.factus.shred.keys.dynamo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.*;
import lombok.NonNull;
import org.factcast.factus.shred.*;
import org.factcast.factus.shred.keys.*;
import org.factcast.factus.shred.keys.dynamo.utils.TestIntegration;
import org.factcast.factus.shred.metrics.CryptoMetrics;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.containers.localstack.LocalStackContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

@Testcontainers
class DynamoDBCryptoKeyRepositoryIntegrationTest {
  private static String TABLE_NAME = "foo";

  CryptoEngine engine = new JDKCryptoEngine(CryptoInitializationVector.of("mysecret"));
  CryptoMetrics metrics = new CryptoMetrics.NOP();

  @Container
  static LocalStackContainer localstack =
      new LocalStackContainer().withServices(LocalStackContainer.Service.DYNAMODB);

  @BeforeAll
  public static void setUp() {
    final DynamoDbClient client = getClient();

    client.createTable(
        CreateTableRequest.builder()
            .tableName(TABLE_NAME)
            .keySchema(
                KeySchemaElement.builder().keyType(KeyType.HASH).attributeName("subjectId").build())
            .provisionedThroughput(
                ProvisionedThroughput.builder()
                    .readCapacityUnits(10L)
                    .writeCapacityUnits(10L)
                    .build())
            .attributeDefinitions(
                AttributeDefinition.builder()
                    .attributeName("subjectId")
                    .attributeType(ScalarAttributeType.S)
                    .build())
            .build());

    final DescribeTableRequest describeTable =
        DescribeTableRequest.builder().tableName(TABLE_NAME).build();

    client.waiter().waitUntilTableExists(describeTable);
  }

  @TestIntegration
  void testFindKeyForAbsent() {
    final DynamoDbClient client = getClient();

    final CryptoSubjectId subjectId = CryptoSubjectId.of(UUID.randomUUID());
    final CryptoKeySize size = CryptoKeySize.of(128);
    final CryptoAlgorithm algorithm = CryptoAlgorithm.AES_CBC;

    final DynamoDBCryptoKeyRepository uut =
        new DynamoDBCryptoKeyRepository(engine, client, metrics, TABLE_NAME);
    final Optional<CryptoKey> result = uut.findKeyFor(subjectId, algorithm, size);

    assertFalse(result.isPresent());
  }

  @TestIntegration
  void testFindKeyForPresent() {
    final DynamoDbClient client = getClient();

    final CryptoSubjectId subjectId = CryptoSubjectId.of(UUID.randomUUID());
    final CryptoKeySize size = CryptoKeySize.of(128);
    final CryptoAlgorithm algorithm = CryptoAlgorithm.AES_CBC;
    final CryptoKey key = engine.generateKey(algorithm, size);

    addExampleKey(subjectId, algorithm, size, key);

    final DynamoDBCryptoKeyRepository uut =
        new DynamoDBCryptoKeyRepository(engine, client, metrics, TABLE_NAME);
    final Optional<CryptoKey> result = uut.findKeyFor(subjectId, algorithm, size);

    assertTrue(result.isPresent());
    assertEquals(result.get().getBase64(), key.getBase64());
  }

  @TestIntegration
  void testGetOrCreateKeyForSameKeyAndSameSubjectId() {
    final DynamoDbClient client = getClient();

    final CryptoSubjectId subjectId = CryptoSubjectId.of(UUID.randomUUID());
    final CryptoKeySize size = CryptoKeySize.of(128);
    final CryptoAlgorithm algorithm = CryptoAlgorithm.AES_CBC;

    final DynamoDBCryptoKeyRepository uut =
        new DynamoDBCryptoKeyRepository(engine, client, metrics, TABLE_NAME);
    final CryptoKey createdKey = uut.getOrCreateKeyFor(subjectId, algorithm, size);
    final Optional<CryptoKey> foundKey = uut.findKeyFor(subjectId, algorithm, size);

    assertTrue(foundKey.isPresent());
    assertEquals(createdKey, foundKey.get());
  }

  @TestIntegration
  void testGetOrCreateKeyForMultipleSizesButSameSubjectId() {
    final DynamoDbClient client = getClient();

    final CryptoSubjectId subjectId = CryptoSubjectId.of(UUID.randomUUID());
    final CryptoKeySize size128 = CryptoKeySize.of(128);
    final CryptoKeySize size192 = CryptoKeySize.of(192);
    final CryptoAlgorithm algorithm = CryptoAlgorithm.AES_CBC;

    final DynamoDBCryptoKeyRepository uut =
        new DynamoDBCryptoKeyRepository(engine, client, metrics, TABLE_NAME);

    final CryptoKey createdKey128 = uut.getOrCreateKeyFor(subjectId, algorithm, size128);
    final CryptoKey createdKey192 = uut.getOrCreateKeyFor(subjectId, algorithm, size192);
    final CryptoKey getOrCreateKey128 = uut.getOrCreateKeyFor(subjectId, algorithm, size128);
    final Optional<CryptoKey> findKey128 = uut.findKeyFor(subjectId, algorithm, size128);
    final CryptoKey getOrCreateKey192 = uut.getOrCreateKeyFor(subjectId, algorithm, size192);
    final Optional<CryptoKey> findKey192 = uut.findKeyFor(subjectId, algorithm, size192);

    assertEquals(createdKey128, getOrCreateKey128);
    assertTrue(findKey128.isPresent());
    assertEquals(getOrCreateKey128, findKey128.get());
    assertNotEquals(createdKey128, createdKey192);
    assertTrue(findKey192.isPresent());
    assertEquals(findKey192.get(), createdKey192);
    assertEquals(createdKey192, getOrCreateKey192);
  }

  @TestIntegration
  void testGetOrCreateKeyForRaceConditionBetweenMultipleClients() {
    final DynamoDbClient client = getClient();

    final CryptoSubjectId subjectId = CryptoSubjectId.of(UUID.randomUUID());
    final CryptoKeySize size128 = CryptoKeySize.of(128);
    final CryptoAlgorithm algorithm = CryptoAlgorithm.AES_CBC;
    final CryptoKey key = engine.generateKey(algorithm, size128);

    final RaceConditionCryptoKeyRepository uut =
        new RaceConditionCryptoKeyRepository(engine, client, metrics, TABLE_NAME, key);

    final CryptoKey createdKey = uut.getOrCreateKeyFor(subjectId, algorithm, size128);

    assertEquals(createdKey, key);
  }

  class RaceConditionCryptoKeyRepository extends DynamoDBCryptoKeyRepository {
    private final CryptoKey key;

    public RaceConditionCryptoKeyRepository(
        @NonNull CryptoEngine engine,
        @NonNull DynamoDbClient dynamoDB,
        @NonNull CryptoMetrics metrics,
        @NonNull String tableName,
        CryptoKey key) {
      super(engine, dynamoDB, metrics, tableName);

      this.key = key;
    }

    @Override
    protected CryptoKey createCryptoKey(
        CryptoSubjectId subjectId, CryptoAlgorithm algorithm, CryptoKeySize size) {
      addExampleKey(subjectId, algorithm, size, key);

      return super.createCryptoKey(subjectId, algorithm, size);
    }
  }

  private void addExampleKey(
      CryptoSubjectId subjectId, CryptoAlgorithm algorithm, CryptoKeySize size, CryptoKey key) {
    final DynamoDbClient client = getClient();

    final HashMap<String, AttributeValue> item = new HashMap<>();
    item.put("subjectId", AttributeValue.fromS(subjectId.getId().toString()));
    item.put(
        Utils.generateKeyPropertyName(algorithm, size),
        AttributeValue.fromB(SdkBytes.fromByteArray(key.getBytes())));

    final PutItemRequest request =
        PutItemRequest.builder().tableName(TABLE_NAME).item(item).build();

    client.putItem(request);
  }

  private static DynamoDbClient getClient() {
    final URI endpointOverride =
        localstack.getEndpointOverride(LocalStackContainer.Service.DYNAMODB);
    return DynamoDbClient.builder()
        .endpointOverride(endpointOverride)
        .region(Region.of(localstack.getRegion()))
        .build();
  }
}
