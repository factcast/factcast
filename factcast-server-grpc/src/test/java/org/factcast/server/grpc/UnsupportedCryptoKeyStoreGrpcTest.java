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
package org.factcast.server.grpc;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.FactStore;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

class UnsupportedCryptoKeyStoreGrpcTest extends AbstractCryptoKeyGrpcTest {
  @MockitoBean FactStore store;

  @Test
  void defaultKeyMethodsReportFailedPreconditionAndOrdinaryCallsStillWork() {
    var id = new CryptoKeyId(UUID.randomUUID(), "AES", 256);
    // Exercise the inherited methods of a store that only implements ordinary fact operations.
    doCallRealMethod().when(store).findKeyFor(any());
    doCallRealMethod().when(store).getOrCreateKeyFor(any());
    when(store.currentTime()).thenReturn(123L);
    var client = client("publisher", "test-only");

    assertThat(client.currentTime()).isEqualTo(123L);
    assertUnsupported(() -> client.findKeyFor(id));
    assertUnsupported(() -> client.getOrCreateKeyFor(id));
    assertThat(client.currentTime()).isEqualTo(123L);
    verify(store).findKeyFor(id);
    verify(store).getOrCreateKeyFor(id);
  }

  private static void assertUnsupported(ThrowingCallable operation) {
    assertThatThrownBy(operation)
        .isInstanceOfSatisfying(
            StatusRuntimeException.class,
            e -> {
              assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.FAILED_PRECONDITION);
              assertThat(e.getStatus().getDescription())
                  .isEqualTo("The configured FactStore does not support CryptoShred keys");
            });
  }
}
