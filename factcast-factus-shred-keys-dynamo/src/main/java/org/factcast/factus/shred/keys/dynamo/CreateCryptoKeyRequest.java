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

import lombok.NonNull;
import lombok.Value;
import org.factcast.factus.shred.*;
import org.factcast.factus.shred.keys.*;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ReturnValue;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

@Value(staticConstructor = "of")
class CreateCryptoKeyRequest {
  @NonNull private final CryptoSubjectId subjectId;

  @NonNull private final CryptoAlgorithm algorithm;

  @NonNull private final CryptoKeySize size;

  @NonNull private final CryptoKey key;

  @NonNull private final String tableName;

  UpdateItemRequest toDynamoRequest() {
    return UpdateItemRequest.builder()
        .tableName(tableName)
        .key(Utils.subjectIdToKeyAttributeMap(subjectId))
        .conditionExpression("attribute_not_exists(#k)")
        .updateExpression("SET #k = :v")
        .expressionAttributeNames(Maps.of("#k", Utils.generateKeyPropertyName(algorithm, size)))
        .returnValues(ReturnValue.ALL_NEW)
        .expressionAttributeValues(
            Maps.of(":v", AttributeValue.fromB(SdkBytes.fromByteArray(key.getBytes()))))
        .build();
  }
}
