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

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.factcast.core.store.CorruptCryptoKeyException;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKey;
import org.factcast.shred.keys.CryptoKeyGenerator;
import org.factcast.shred.keys.CryptoKeyNotFoundAfterCreatingException;
import org.factcast.shred.keys.CryptoKeySize;
import org.factcast.shred.metrics.CryptoMetrics;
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
  private static final CryptoKeyId KEY_ID = new CryptoKeyId(SUBJECT_ID, ALGORITHM, KEY_SIZE);
  private static final String TABLE_NAME = "crypto-keys";
  private static final String KEY_ATTRIBUTE = "AES128";

  @Mock private CryptoKeyGenerator keyGenerator;

  @Mock private DynamoDbClient dynamoDb;

  @Spy private CryptoMetrics metrics = new CryptoMetrics.NOP();

  @Test
  void findKeyForReturnsTheStoredKeyAndUsesAConsistentRead() {
    byte[] expectedKey = {1, 2, 3};
    when(dynamoDb.getItem(any(GetItemRequest.class))).thenReturn(responseWith(expectedKey));

    var key = store().findKeyFor(KEY_ID);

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
    verifyNoInteractions(keyGenerator);
  }

  @Test
  void findKeyForReturnsEmptyWhenDynamoDbHasNoItem() {
    GetItemResponse absentResponse = responseWithoutItem();
    when(dynamoDb.getItem(any(GetItemRequest.class))).thenReturn(absentResponse);

    var key = store().findKeyFor(KEY_ID);

    assertThat(key).isEmpty();
    verify(dynamoDb).getItem(any(GetItemRequest.class));
  }

  @Test
  void rejectsMalformedAttributesWithoutGeneratingOrWritingAKey() {
    var keys = store();
    for (var attribute :
        List.of(
            AttributeValue.fromS("invalid"),
            AttributeValue.fromNul(true),
            AttributeValue.fromB(SdkBytes.fromByteArray(new byte[0])))) {
      var response = GetItemResponse.builder().item(Map.of(KEY_ATTRIBUTE, attribute)).build();
      when(dynamoDb.getItem(any(GetItemRequest.class))).thenReturn(response);

      assertThatThrownBy(() -> keys.findKeyFor(KEY_ID))
          .isInstanceOf(CorruptCryptoKeyException.class);
      assertThatThrownBy(() -> keys.getOrCreateKeyFor(KEY_ID))
          .isInstanceOf(CorruptCryptoKeyException.class);
    }
    verifyNoInteractions(keyGenerator);
    verify(dynamoDb, never()).updateItem(any(UpdateItemRequest.class));
  }

  @Test
  void rejectsAnEmptyGeneratedKeyBeforeUpdate() {
    when(dynamoDb.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().build());
    when(keyGenerator.generateKey(any(), any())).thenReturn(CryptoKey.fromBytes(new byte[0]));

    DynamoDBCryptoKeyStore store = store();
    assertThatThrownBy(() -> store.getOrCreateKeyFor(KEY_ID))
        .isInstanceOf(CorruptCryptoKeyException.class);
    verify(dynamoDb, never()).updateItem(any(UpdateItemRequest.class));
  }

  @Test
  void rejectsAnEmptyKeyInTheUpdateResponse() {
    when(dynamoDb.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().build());
    when(keyGenerator.generateKey(any(), any())).thenReturn(CryptoKey.fromBytes(new byte[16]));
    when(dynamoDb.updateItem(any(UpdateItemRequest.class)))
        .thenReturn(responseWithUpdatedKey(new byte[0]));

    DynamoDBCryptoKeyStore store = store();
    assertThatThrownBy(() -> store.getOrCreateKeyFor(KEY_ID))
        .isInstanceOf(CorruptCryptoKeyException.class);
    verify(metrics, never()).notifyKeyCreation();
  }

  @Test
  void getOrCreateKeyForReusesAnExistingKeyWithoutCreatingOne() {
    byte[] storedKey = {1, 2, 3};
    when(dynamoDb.getItem(any(GetItemRequest.class))).thenReturn(responseWith(storedKey));

    byte[] key = store().getOrCreateKeyFor(KEY_ID);

    assertThat(key).containsExactly(storedKey);
    verify(dynamoDb).getItem(any(GetItemRequest.class));
    verify(dynamoDb, never()).updateItem(any(UpdateItemRequest.class));
    verifyNoInteractions(keyGenerator);
    verify(metrics, never()).notifyKeyCreation();
  }

  @Test
  void getOrCreateKeyForCreatesTheMissingKeyAndReturnsThePersistedValue() {
    byte[] generatedKey = {1, 2, 3};
    byte[] persistedKey = {4, 5, 6};
    GetItemResponse absentResponse = responseWithoutItem();
    when(dynamoDb.getItem(any(GetItemRequest.class))).thenReturn(absentResponse);
    when(keyGenerator.generateKey(any(CryptoAlgorithm.class), any(CryptoKeySize.class)))
        .thenReturn(CryptoKey.fromBytes(generatedKey));
    when(dynamoDb.updateItem(any(UpdateItemRequest.class)))
        .thenReturn(responseWithUpdatedKey(persistedKey));

    byte[] key = store().getOrCreateKeyFor(KEY_ID);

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
    verify(keyGenerator).generateKey(algorithm.capture(), keySize.capture());
    assertThat(algorithm.getValue()).isEqualTo(CryptoAlgorithm.of(ALGORITHM));
    assertThat(keySize.getValue().asInt()).isEqualTo(KEY_SIZE);
    verify(metrics).notifyKeyCreation();
    verify(metrics).timedCreateKey(any());
  }

  @Test
  void sendsTheSameSdkRequestsAsReleasedCryptoShredForIdenticalInputs() {
    byte[] candidate = new byte[16];
    candidate[0] = (byte) 0xff;
    var legacyEngine = mock(eu.prismacapacity.cryptoshred.core.CryptoEngine.class);
    when(legacyEngine.generateKey(any(), any()))
        .thenReturn(eu.prismacapacity.cryptoshred.core.keys.CryptoKey.fromBytes(candidate));
    when(keyGenerator.generateKey(any(), any())).thenReturn(CryptoKey.fromBytes(candidate));
    when(dynamoDb.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().build());
    when(dynamoDb.updateItem(any(UpdateItemRequest.class)))
        .thenReturn(responseWithUpdatedKey(candidate));

    var legacy =
        new eu.prismacapacity.cryptoshred.cloud.aws.DynamoDBCryptoKeyRepository(
            legacyEngine,
            dynamoDb,
            new eu.prismacapacity.cryptoshred.core.metrics.CryptoMetrics.NOP(),
            TABLE_NAME);
    legacy.getOrCreateKeyFor(
        eu.prismacapacity.cryptoshred.core.CryptoSubjectId.of(SUBJECT_ID),
        eu.prismacapacity.cryptoshred.core.CryptoAlgorithm.of(ALGORITHM),
        eu.prismacapacity.cryptoshred.core.keys.CryptoKeySize.of(KEY_SIZE));
    store().getOrCreateKeyFor(KEY_ID);

    var reads = ArgumentCaptor.forClass(GetItemRequest.class);
    var writes = ArgumentCaptor.forClass(UpdateItemRequest.class);
    var calls = inOrder(dynamoDb);
    calls.verify(dynamoDb).getItem(reads.capture());
    calls.verify(dynamoDb).updateItem(writes.capture());
    calls.verify(dynamoDb).getItem(reads.capture());
    calls.verify(dynamoDb).updateItem(writes.capture());
    verifyNoMoreInteractions(dynamoDb);
    assertThat(reads.getAllValues().get(1)).isEqualTo(reads.getAllValues().get(0));
    assertThat(writes.getAllValues().get(1)).isEqualTo(writes.getAllValues().get(0));
  }

  @Test
  void getOrCreateKeyForFailsWhenDynamoDbDoesNotReturnTheCreatedKey() {
    byte[] generatedKey = {1, 2, 3};
    GetItemResponse absentResponse = responseWithoutItem();
    when(dynamoDb.getItem(any(GetItemRequest.class))).thenReturn(absentResponse);
    when(keyGenerator.generateKey(any(CryptoAlgorithm.class), any(CryptoKeySize.class)))
        .thenReturn(CryptoKey.fromBytes(generatedKey));
    when(dynamoDb.updateItem(any(UpdateItemRequest.class)))
        .thenReturn(UpdateItemResponse.builder().attributes(Map.of()).build());

    DynamoDBCryptoKeyStore store = store();
    assertThatThrownBy(() -> store.getOrCreateKeyFor(KEY_ID))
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
    when(keyGenerator.generateKey(any(CryptoAlgorithm.class), any(CryptoKeySize.class)))
        .thenReturn(CryptoKey.fromBytes(new byte[] {1, 2, 3}));
    when(dynamoDb.updateItem(any(UpdateItemRequest.class)))
        .thenThrow(ConditionalCheckFailedException.builder().build());

    byte[] key = store().getOrCreateKeyFor(KEY_ID);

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
    when(keyGenerator.generateKey(any(CryptoAlgorithm.class), any(CryptoKeySize.class)))
        .thenReturn(CryptoKey.fromBytes(new byte[] {1, 2, 3}));
    when(dynamoDb.updateItem(any(UpdateItemRequest.class)))
        .thenThrow(ConditionalCheckFailedException.builder().build());

    DynamoDBCryptoKeyStore store = store();
        assertThatThrownBy(() -> store.getOrCreateKeyFor(KEY_ID))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("DynamoDB consistent read failed.");

    verify(metrics, never()).notifyKeyCreationAfterConflict();
  }

  @Test
  void operationsRejectNullKeyIds() {
    DynamoDBCryptoKeyStore store = store();

    assertThatThrownBy(() -> store.findKeyFor(null)).isInstanceOf(NullPointerException.class);
    assertThatThrownBy(() -> store.getOrCreateKeyFor(null))
        .isInstanceOf(NullPointerException.class);
  }

  @Test
  void propagatesBackendErrorsWithoutTreatingThemAsMissingKeysOrWriteConflicts() {
    var failure =
        software.amazon.awssdk.services.dynamodb.model.DynamoDbException.builder()
            .message("Test backend failure")
            .build();
    when(dynamoDb.getItem(any(GetItemRequest.class))).thenThrow(failure);
    assertThatThrownBy(() -> store().getOrCreateKeyFor(KEY_ID)).isSameAs(failure);
    verifyNoInteractions(keyGenerator);

    doReturn(responseWithoutItem()).when(dynamoDb).getItem(any(GetItemRequest.class));
    when(keyGenerator.generateKey(any(), any())).thenReturn(CryptoKey.fromBytes(new byte[16]));
    when(dynamoDb.updateItem(any(UpdateItemRequest.class))).thenThrow(failure);
    assertThatThrownBy(() -> store().getOrCreateKeyFor(KEY_ID)).isSameAs(failure);
    verify(metrics, never()).notifyKeyCreationAfterConflict();
  }

  private DynamoDBCryptoKeyStore store() {
    return new DynamoDBCryptoKeyStore(keyGenerator, dynamoDb, metrics, TABLE_NAME);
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
