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

import java.util.Map;
import java.util.Optional;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.factcast.core.store.CorruptCryptoKeyException;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKeyGenerator;
import org.factcast.shred.keys.CryptoKeyNotFoundAfterCreatingException;
import org.factcast.shred.keys.CryptoKeySize;
import org.factcast.shred.metrics.CryptoMetrics;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

// Adapted from CryptoShred, copyright © 2020–2023 PRISMA European Capacity Platform GmbH.
@RequiredArgsConstructor
public final class DynamoDBCryptoKeyStore implements CryptoKeyStore {
  @NonNull private final CryptoKeyGenerator keyGenerator;
  @NonNull private final DynamoDbClient dynamo;
  @NonNull private final CryptoMetrics metrics;
  @NonNull private final String tableName;

  private record DynamoKey(
      Map<String, AttributeValue> partitionKey, CryptoAlgorithm algorithm, CryptoKeySize size) {
    static DynamoKey from(CryptoKeyId id) {
      return new DynamoKey(
          Map.of("subjectId", AttributeValue.fromS(id.subjectId().toString())),
          CryptoAlgorithm.of(id.algorithm()),
          CryptoKeySize.of(id.keySizeBits()));
    }

    String attributeName() {
      // Existing CryptoShred tables concatenate the algorithm ID and bit count, e.g. AES256.
      return algorithm.getId() + size.asInt();
    }

    Optional<byte[]> readFrom(Map<String, AttributeValue> item) {
      var attribute = item == null ? null : item.get(attributeName());
      if (attribute == null) return Optional.empty();

      // A present attribute of the wrong DynamoDB type must never look like a shredded key.
      var binary = attribute.b();
      if (binary == null) throw new CorruptCryptoKeyException();
      byte[] bytes = binary.asByteArray();
      if (bytes.length == 0) throw new CorruptCryptoKeyException();
      return Optional.of(bytes);
    }
  }

  @Override
  public Optional<byte[]> findKeyFor(@NonNull CryptoKeyId id) {
    return find(DynamoKey.from(id));
  }

  private Optional<byte[]> find(DynamoKey key) {
    metrics.notifyKeyLookUp();
    var request =
        GetItemRequest.builder()
            .tableName(tableName)
            .key(key.partitionKey())
            .consistentRead(true)
            .projectionExpression(key.attributeName())
            .build();
    return key.readFrom(metrics.timedFindKey(() -> dynamo.getItem(request).item()));
  }

  @Override
  public byte[] getOrCreateKeyFor(@NonNull CryptoKeyId id) {
    var key = DynamoKey.from(id);
    return find(key).orElseGet(() -> create(key));
  }

  private byte[] create(DynamoKey key) {
    byte[] candidate = keyGenerator.generateKey(key.algorithm(), key.size()).getBytes();
    if (candidate.length == 0) throw new CorruptCryptoKeyException();
    var request =
        UpdateItemRequest.builder()
            .tableName(tableName)
            .key(key.partitionKey())
            .conditionExpression("attribute_not_exists(#k)")
            .updateExpression("SET #k = :v")
            .expressionAttributeNames(Map.of("#k", key.attributeName()))
            .expressionAttributeValues(
                Map.of(":v", AttributeValue.fromB(SdkBytes.fromByteArray(candidate))))
            .returnValues(ReturnValue.ALL_NEW)
            .build();
    try {
      var result = metrics.timedCreateKey(() -> dynamo.updateItem(request));
      byte[] persisted =
          key.readFrom(result.attributes())
              .orElseThrow(
                  () ->
                      new CryptoKeyNotFoundAfterCreatingException(
                          "Something weird happened. Check DynamoDB config."));
      metrics.notifyKeyCreation();
      return persisted;
    } catch (ConditionalCheckFailedException conflict) {
      // A direct CryptoShred client or another server won the conditional write.
      byte[] winner =
          find(key)
              .orElseThrow(() -> new IllegalStateException("DynamoDB consistent read failed."));
      metrics.notifyKeyCreationAfterConflict();
      return winner;
    }
  }
}
