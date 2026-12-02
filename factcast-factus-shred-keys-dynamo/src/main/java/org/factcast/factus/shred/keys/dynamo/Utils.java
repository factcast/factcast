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

import java.util.*;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

class Utils {
  static Map<String, AttributeValue> subjectIdToKeyAttributeMap(UUID subjectId) {
    return Maps.of("subjectId", AttributeValue.fromS(subjectId.toString()));
  }

  static String generateKeyPropertyName(String algorithm, int size) {
    return algorithm + size;
  }

  static Optional<byte[]> extractCryptoKeyFromItem(
      String algorithm, int size, Map<String, AttributeValue> item) {
    String keyAttributePath = Utils.generateKeyPropertyName(algorithm, size);
    AttributeValue keyAttributeValue = item.get(keyAttributePath);

    if (keyAttributeValue == null) {
      return Optional.empty();
    }

    SdkBytes bytes = keyAttributeValue.b();

    if (bytes == null) {
      return Optional.empty();
    } else return Optional.of(bytes.asByteArray());
  }
}
