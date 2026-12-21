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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.Map;
import java.util.UUID;
import org.factcast.factus.shred.CryptoAlgorithm;
import org.factcast.factus.shred.CryptoEngine;
import org.factcast.factus.shred.keys.CryptoKey;
import org.factcast.factus.shred.keys.CryptoKeyNotFoundAfterCreatingException;
import org.factcast.factus.shred.keys.CryptoKeySize;
import org.factcast.factus.shred.metrics.CryptoMetrics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.ReturnValue;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemResponse;

@ExtendWith(MockitoExtension.class)
class DynamoDBCryptoKeyStoreTest {

  private static final UUID SUBJECT_ID = UUID.fromString("a6bcaa06-0792-4c75-9e15-b490cf9e3ce1");
  private static final String ALGORITHM = "AES";
  private static final int KEY_SIZE = 128;
  private static final String TABLE_NAME = "crypto-keys";
  private static final String KEY_ATTRIBUTE = "AES128";

  @Mock private CryptoEngine engine;

  @Mock private DynamoDbClient dynamoDb;

  @Spy private CryptoMetrics metrics = new CryptoMetrics.NOP();

  @Test
  void findKeyForReturnsTheStoredKeyAndUsesAConsistentRead() {
    byte[] expectedKey = {1, 2, 3};
    when(dynamoDb.getItem(any(GetItemRequest.class))).thenReturn(responseWith(expectedKey));

    var key = store().findKeyFor(SUBJECT_ID, ALGORITHM, KEY_SIZE);

    assertThat(key).hasValueSatisfying(actual -> assertThat(actual).containsExactly(expectedKey));
    ArgumentCaptor<GetItemRequest> request = ArgumentCaptor.forClass(GetItemRequest.class);
    verify(dynamoDb).getItem(request.capture());
    assertThat(request.getValue().tableName()).isEqualTo(TABLE_NAME);
    assertThat(request.getValue().consistentRead()).isTrue();
    assertThat(request.getValue().projectionExpression()).isEqualTo(KEY_ATTRIBUTE);
    assertThat(request.getValue().key())
        .containsEntry("subjectId", AttributeValue.fromS(SUBJECT_ID.toString()));
    verify(metrics).notifyKeyLookUp();
    verify(metrics).timedFindKey(any());
    verifyNoInteractions(engine);
  }

  @Test
  void findKeyForReturnsEmptyWhenDynamoDbHasNoItem() {
    GetItemResponse absentResponse = responseWithoutItem();
    when(dynamoDb.getItem(any(GetItemRequest.class))).thenReturn(absentResponse);

    var key = store().findKeyFor(SUBJECT_ID, ALGORITHM, KEY_SIZE);

    assertThat(key).isEmpty();
    verify(dynamoDb).getItem(any(GetItemRequest.class));
  }

  @Test
  void getOrCreateKeyForReusesAnExistingKeyWithoutCreatingOne() {
    byte[] storedKey = {1, 2, 3};
    when(dynamoDb.getItem(any(GetItemRequest.class))).thenReturn(responseWith(storedKey));

    byte[] key = store().getOrCreateKeyFor(SUBJECT_ID, ALGORITHM, KEY_SIZE);

    assertThat(key).containsExactly(storedKey);
    verify(dynamoDb).getItem(any(GetItemRequest.class));
    verify(dynamoDb, never()).updateItem(any(UpdateItemRequest.class));
    verifyNoInteractions(engine);
    verify(metrics, never()).notifyKeyCreation();
  }

  @Test
  void getOrCreateKeyForCreatesTheMissingKeyAndReturnsThePersistedValue() {
    byte[] generatedKey = {1, 2, 3};
    byte[] persistedKey = {4, 5, 6};
    GetItemResponse absentResponse = responseWithoutItem();
    when(dynamoDb.getItem(any(GetItemRequest.class))).thenReturn(absentResponse);
    when(engine.generateKey(any(CryptoAlgorithm.class), any(CryptoKeySize.class)))
        .thenReturn(CryptoKey.fromBytes(generatedKey));
    when(dynamoDb.updateItem(any(UpdateItemRequest.class)))
        .thenReturn(responseWithUpdatedKey(persistedKey));

    byte[] key = store().getOrCreateKeyFor(SUBJECT_ID, ALGORITHM, KEY_SIZE);

    assertThat(key).containsExactly(persistedKey);
    ArgumentCaptor<UpdateItemRequest> request = ArgumentCaptor.forClass(UpdateItemRequest.class);
    verify(dynamoDb).updateItem(request.capture());
    assertThat(request.getValue().tableName()).isEqualTo(TABLE_NAME);
    assertThat(request.getValue().key())
        .containsEntry("subjectId", AttributeValue.fromS(SUBJECT_ID.toString()));
    assertThat(request.getValue().conditionExpression()).isEqualTo("attribute_not_exists(#k)");
    assertThat(request.getValue().updateExpression()).isEqualTo("SET #k = :v");
    assertThat(request.getValue().expressionAttributeNames()).containsEntry("#k", KEY_ATTRIBUTE);
    assertThat(request.getValue().expressionAttributeValues().get(":v").b().asByteArray())
        .containsExactly(generatedKey);
    assertThat(request.getValue().returnValues()).isEqualTo(ReturnValue.ALL_NEW);
    ArgumentCaptor<CryptoAlgorithm> algorithm = ArgumentCaptor.forClass(CryptoAlgorithm.class);
    ArgumentCaptor<CryptoKeySize> keySize = ArgumentCaptor.forClass(CryptoKeySize.class);
    verify(engine).generateKey(algorithm.capture(), keySize.capture());
    assertThat(algorithm.getValue()).isEqualTo(CryptoAlgorithm.of(ALGORITHM));
    assertThat(keySize.getValue().asInt()).isEqualTo(KEY_SIZE);
    verify(metrics).notifyKeyCreation();
    verify(metrics).timedCreateKey(any());
  }

  @Test
  void getOrCreateKeyForFailsWhenDynamoDbDoesNotReturnTheCreatedKey() {
    byte[] generatedKey = {1, 2, 3};
    GetItemResponse absentResponse = responseWithoutItem();
    when(dynamoDb.getItem(any(GetItemRequest.class))).thenReturn(absentResponse);
    when(engine.generateKey(any(CryptoAlgorithm.class), any(CryptoKeySize.class)))
        .thenReturn(CryptoKey.fromBytes(generatedKey));
    when(dynamoDb.updateItem(any(UpdateItemRequest.class)))
        .thenReturn(UpdateItemResponse.builder().attributes(Map.of()).build());

    assertThatThrownBy(() -> store().getOrCreateKeyFor(SUBJECT_ID, ALGORITHM, KEY_SIZE))
        .isInstanceOf(CryptoKeyNotFoundAfterCreatingException.class)
        .hasMessage("Something weird happened. Check DynamoDB config.");

    verify(metrics, never()).notifyKeyCreation();
  }

  @Test
  void getOrCreateKeyForReturnsTheConcurrentCreationAfterAConditionalWriteFailure() {
    byte[] concurrentKey = {7, 8, 9};
    GetItemResponse absentResponse = responseWithoutItem();
    when(dynamoDb.getItem(any(GetItemRequest.class)))
        .thenReturn(absentResponse, responseWith(concurrentKey));
    when(engine.generateKey(any(CryptoAlgorithm.class), any(CryptoKeySize.class)))
        .thenReturn(CryptoKey.fromBytes(new byte[] {1, 2, 3}));
    when(dynamoDb.updateItem(any(UpdateItemRequest.class)))
        .thenThrow(ConditionalCheckFailedException.builder().build());

    byte[] key = store().getOrCreateKeyFor(SUBJECT_ID, ALGORITHM, KEY_SIZE);

    assertThat(key).containsExactly(concurrentKey);
    verify(dynamoDb, times(2)).getItem(any(GetItemRequest.class));
    verify(dynamoDb).updateItem(any(UpdateItemRequest.class));
    verify(metrics).notifyKeyCreationAfterConflict();
    verify(metrics, never()).notifyKeyCreation();
  }

  @Test
  void getOrCreateKeyForFailsWhenTheConcurrentKeyCannotBeRead() {
    GetItemResponse absentResponse = responseWithoutItem();
    when(dynamoDb.getItem(any(GetItemRequest.class))).thenReturn(absentResponse);
    when(engine.generateKey(any(CryptoAlgorithm.class), any(CryptoKeySize.class)))
        .thenReturn(CryptoKey.fromBytes(new byte[] {1, 2, 3}));
    when(dynamoDb.updateItem(any(UpdateItemRequest.class)))
        .thenThrow(ConditionalCheckFailedException.builder().build());

    assertThatThrownBy(() -> store().getOrCreateKeyFor(SUBJECT_ID, ALGORITHM, KEY_SIZE))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("DynamoDB consistent read failed.");

    verify(metrics, never()).notifyKeyCreationAfterConflict();
  }

  @Test
  void operationsRejectNullSubjectIdAndAlgorithm() {
    DynamoDBCryptoKeyStore store = store();

    assertThatThrownBy(() -> store.findKeyFor(null, ALGORITHM, KEY_SIZE))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> store.findKeyFor(SUBJECT_ID, null, KEY_SIZE))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> store.getOrCreateKeyFor(null, ALGORITHM, KEY_SIZE))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> store.getOrCreateKeyFor(SUBJECT_ID, null, KEY_SIZE))
        .isInstanceOf(NullPointerException.class);
  }

  private DynamoDBCryptoKeyStore store() {
    return new DynamoDBCryptoKeyStore(engine, dynamoDb, metrics, TABLE_NAME);
  }

  private GetItemResponse responseWith(byte[] key) {
    return GetItemResponse.builder()
        .item(Map.of(KEY_ATTRIBUTE, AttributeValue.fromB(SdkBytes.fromByteArray(key))))
        .build();
  }

  private GetItemResponse responseWithoutItem() {
    GetItemResponse response = mock(GetItemResponse.class);
    when(response.item()).thenReturn(null);
    return response;
  }

  private UpdateItemResponse responseWithUpdatedKey(byte[] key) {
    return UpdateItemResponse.builder()
        .attributes(Map.of(KEY_ATTRIBUTE, AttributeValue.fromB(SdkBytes.fromByteArray(key))))
        .build();
  }
}
