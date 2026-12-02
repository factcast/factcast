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

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.factcast.factus.shred.*;
import org.factcast.factus.shred.keys.CryptoKeySize;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;

class GetCryptoKeyRequestTest {
  CryptoSubjectId subjectId = CryptoSubjectId.of(UUID.randomUUID());
  CryptoAlgorithm algorithm = CryptoAlgorithm.AES_CBC;
  CryptoKeySize size = CryptoKeySize.BIT_256;

  @Test
  void toDynamoRequest() {
    final GetCryptoKeyRequest request = GetCryptoKeyRequest.of(subjectId, algorithm, size, "foo");

    final GetItemRequest dynamoRequest = request.toDynamoRequest();

    assertTrue(dynamoRequest.consistentRead());
  }
}
