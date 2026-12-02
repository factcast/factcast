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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.*;
import org.factcast.factus.shred.*;
import org.factcast.factus.shred.keys.*;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

class UtilsTest {

  @Test
  void subjectIdToKeyAttributeMap() {
    org.factcast.factus.shred.CryptoSubjectId subjectId = CryptoSubjectId.of(UUID.randomUUID());

    Map<String, AttributeValue> attributeMap = Utils.subjectIdToKeyAttributeMap(subjectId);

    assertEquals(attributeMap.get("subjectId").s(), subjectId.getId().toString());
    assertEquals(1, attributeMap.size());
  }

  @Test
  void generateKeyPropertyName() {
    final CryptoAlgorithm algorithm = CryptoAlgorithm.AES_CBC;
    final CryptoKeySize size = CryptoKeySize.BIT_256;

    final String propertyName = Utils.generateKeyPropertyName(algorithm, size);

    assertEquals("AES256", propertyName);
  }

  @Test
  void testExtractCryptoKeyFromItemForValidItem() {
    final CryptoAlgorithm algorithm = CryptoAlgorithm.AES_CBC;
    final CryptoKeySize size = CryptoKeySize.BIT_256;

    final String propertyName = Utils.generateKeyPropertyName(algorithm, size);
    final byte[] bytes = "foo".getBytes();

    HashMap<String, AttributeValue> item =
        new HashMap<String, AttributeValue>() {
          {
            put(propertyName, AttributeValue.fromB(SdkBytes.fromByteArray(bytes)));
          }
        };

    final Optional<CryptoKey> key = Utils.extractCryptoKeyFromItem(algorithm, size, item);

    assertTrue(key.isPresent());
    assertArrayEquals(key.get().getBytes(), bytes);
  }

  @Test
  void testExtractCryptoKeyFromItemForInvalidAttributeType() {
    final CryptoAlgorithm algorithm = CryptoAlgorithm.AES_CBC;
    final CryptoKeySize size = CryptoKeySize.BIT_256;

    final String propertyName = Utils.generateKeyPropertyName(algorithm, size);
    HashMap<String, AttributeValue> item =
        new HashMap<String, AttributeValue>() {
          {
            put(propertyName, AttributeValue.fromS("foo"));
          }
        };

    Optional<CryptoKey> key = Utils.extractCryptoKeyFromItem(algorithm, size, item);

    assertFalse(key.isPresent());
  }

  @Test
  void testExtractCryptoKeyFromItemForMissingProperty() {
    final CryptoAlgorithm algorithm = CryptoAlgorithm.AES_CBC;
    final CryptoKeySize size = CryptoKeySize.BIT_256;

    final HashMap<String, AttributeValue> item = new HashMap<>();
    final Optional<CryptoKey> key = Utils.extractCryptoKeyFromItem(algorithm, size, item);

    assertFalse(key.isPresent());
  }
}
