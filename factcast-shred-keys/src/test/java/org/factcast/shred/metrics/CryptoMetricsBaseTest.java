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
package org.factcast.shred.metrics;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.*;

public class CryptoMetricsBaseTest {

  final CryptoMetrics.Base uut = new CryptoMetrics.Base() {};

  @Test
  public void notifyMissingKey() {
    assertNotThrows(uut::notifyMissingKey);
  }

  @Test
  public void notifyDecryptionSuccess() {
    assertNotThrows(uut::notifyDecryptionSuccess);
  }

  @Test
  public void notifyDecryptionFailure() {
    assertNotThrows(() -> uut.notifyDecryptionFailure(DecryptionFailureReason.DECRYPTION_FAILED));
    assertThrows(NullPointerException.class, () -> uut.notifyDecryptionFailure(null));
  }

  @Test
  public void notifyKeyLookUp() {
    assertNotThrows(uut::notifyKeyLookUp);
  }

  @Test
  public void notifyKeyCreation() {
    assertNotThrows(uut::notifyKeyCreation);
  }

  @Test
  public void notifyKeyCreationAfterConflict() {
    assertNotThrows(uut::notifyKeyCreationAfterConflict);
  }

  @Test
  public void timedFindKey() {
    assertEquals("key", uut.timedFindKey(() -> "key"));
  }

  @Test
  public void timedCreateKey() {
    assertEquals("key", uut.timedCreateKey(() -> "key"));
  }

  @Test
  public void nopIsABase() {
    assertInstanceOf(CryptoMetrics.Base.class, new CryptoMetrics.NOP());
  }

  public void assertNotThrows(Runnable r) {
    try {
      r.run();
    } catch (Exception e) {
      fail(e);
    }
  }
}
