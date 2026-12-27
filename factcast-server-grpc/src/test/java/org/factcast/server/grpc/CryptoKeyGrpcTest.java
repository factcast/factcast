/*
 * Copyright © 2017-2020 factcast.org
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

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.factcast.core.store.CorruptCryptoKeyException;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.grpc.api.conv.ProtoConverter;
import org.factcast.grpc.api.gen.FactStoreProto.MSG_CryptoKeyRequest;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

class CryptoKeyGrpcTest extends AbstractCryptoKeyGrpcTest {
  private static final UUID SUBJECT = UUID.fromString("94a03982-73f3-4481-bdf8-a8bc8bd106e0");
  private static final CryptoKeyId KEY_ID = new CryptoKeyId(SUBJECT, "AES", 256);
  @MockitoBean CryptoKeyStore backend;

  @Test
  void omittedPermissionGrantsBothOperationsForNewOwners() {
    var application = client("events", "test-only");
    for (int i = 0; i < 2; i++) {
      var keyId = new CryptoKeyId(UUID.randomUUID(), "AES", 256);
      when(backend.getOrCreateKeyFor(keyId)).thenReturn(new byte[32]);
      assertThat(application.findKeyFor(keyId)).isEmpty();
      assertThat(application.getOrCreateKeyFor(keyId)).hasSize(32);
      verify(backend).findKeyFor(keyId);
      verify(backend).getOrCreateKeyFor(keyId);
    }
  }

  @Test
  void explicitFalseDeniesLookupAndCreation() {
    var application = client("disabled", "test-only");
    assertStatus(Status.Code.PERMISSION_DENIED, () -> application.findKeyFor(KEY_ID));
    assertStatus(Status.Code.PERMISSION_DENIED, () -> application.getOrCreateKeyFor(KEY_ID));
    verifyNoInteractions(backend);
  }

  @Test
  void rejectsBadCredentials() {
    assertStatus(
        Status.Code.UNAUTHENTICATED, () -> client("publisher", "wrong").getOrCreateKeyFor(KEY_ID));
    verifyNoInteractions(backend);
  }

  @Test
  void rejectsMalformedWireRequestsBeforeAccessingTheStore() {
    var stub = rawClient("publisher", "test-only");
    var valid =
        MSG_CryptoKeyRequest.newBuilder()
            .setSubjectId(new ProtoConverter().toProto(SUBJECT))
            .setAlgorithm("AES")
            .setKeySizeBits(256)
            .build();

    for (var request :
        List.of(
            valid.toBuilder().clearSubjectId().build(),
            valid.toBuilder().setAlgorithm("AES-CBC").build(),
            valid.toBuilder().setAlgorithm("A".repeat(65)).build(),
            valid.toBuilder().setKeySizeBits(-1).build(),
            valid.toBuilder().setKeySizeBits(0).build(),
            valid.toBuilder().setKeySizeBits(65537).build())) {
      assertStatus(Status.Code.INVALID_ARGUMENT, () -> stub.findKey(request));
      assertStatus(Status.Code.INVALID_ARGUMENT, () -> stub.getOrCreateKey(request));
    }
    verifyNoInteractions(backend);
  }

  @Test
  void reportsCorruptKeysAsDataLossForBothOperations() {
    var publisher = client("publisher", "test-only");
    when(backend.findKeyFor(KEY_ID)).thenThrow(new CorruptCryptoKeyException());
    when(backend.getOrCreateKeyFor(KEY_ID)).thenThrow(new CorruptCryptoKeyException());

    assertStatus(Status.Code.DATA_LOSS, () -> publisher.findKeyFor(KEY_ID));
    assertStatus(Status.Code.DATA_LOSS, () -> publisher.getOrCreateKeyFor(KEY_ID));
  }

  @Test
  void rejectsEmptyKeysReturnedByACustomStore() {
    var publisher = client("publisher", "test-only");
    when(backend.findKeyFor(KEY_ID)).thenReturn(Optional.of(new byte[0]));
    when(backend.getOrCreateKeyFor(KEY_ID)).thenReturn(new byte[0]);

    assertStatus(Status.Code.DATA_LOSS, () -> publisher.findKeyFor(KEY_ID));
    assertStatus(Status.Code.DATA_LOSS, () -> publisher.getOrCreateKeyFor(KEY_ID));
  }

  @Test
  void unrelatedUnsupportedOperationsRemainInternal() {
    var publisher = client("publisher", "test-only");
    when(backend.findKeyFor(KEY_ID))
        .thenThrow(new UnsupportedOperationException("private backend details"));

    assertInternalFailure(() -> publisher.findKeyFor(KEY_ID));
  }

  @Test
  void returnsAStoreFailureWithoutLeakingBackendDetails() {
    var publisher = client("publisher", "test-only");
    var unsupported = new CryptoKeyId(SUBJECT, "Unsupported", 256);
    when(backend.getOrCreateKeyFor(unsupported))
        .thenThrow(new IllegalArgumentException("private backend details"));
    assertInternalFailure(() -> publisher.getOrCreateKeyFor(unsupported));
  }

  private static void assertInternalFailure(ThrowingCallable operation) {
    assertThatThrownBy(operation)
        .isInstanceOfSatisfying(
            StatusRuntimeException.class,
            e -> {
              assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.INTERNAL);
              assertThat(e.getStatus().getDescription()).isEqualTo("Key store operation failed");
            });
  }
}
