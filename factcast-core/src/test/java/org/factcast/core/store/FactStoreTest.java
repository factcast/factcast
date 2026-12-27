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
package org.factcast.core.store;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.UUID;
import lombok.experimental.Delegate;
import org.junit.jupiter.api.Test;

class FactStoreTest {
  // Compile a store with just the operations available before CryptoShred was introduced.
  private static final class LegacyFactStore implements FactStore {
    @Delegate(excludes = CryptoKeyOperations.class)
    private final FactStore delegate = mock(FactStore.class);
  }

  @Test
  void storesWithoutKeySupportRejectBothOperationsAndStillServeFacts() {
    var store = new LegacyFactStore();
    var id = new CryptoKeyId(UUID.randomUUID(), "AES", 256);
    when(store.delegate.latestSerial()).thenReturn(42L);

    assertThatThrownBy(() -> store.findKeyFor(id))
        .isExactlyInstanceOf(UnsupportedCryptoKeyStoreException.class)
        .isInstanceOf(UnsupportedOperationException.class)
        .hasMessageContaining("CryptoShred");
    assertThatThrownBy(() -> store.getOrCreateKeyFor(id))
        .isExactlyInstanceOf(UnsupportedCryptoKeyStoreException.class)
        .isInstanceOf(UnsupportedOperationException.class)
        .hasMessageContaining("CryptoShred");
    assertThat(store.latestSerial()).isEqualTo(42L);
  }
}
