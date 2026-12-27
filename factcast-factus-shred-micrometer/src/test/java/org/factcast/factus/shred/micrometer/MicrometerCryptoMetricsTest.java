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
package org.factcast.factus.shred.micrometer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.function.Supplier;
import org.factcast.shred.metrics.DecryptionFailureReason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
public class MicrometerCryptoMetricsTest {

  @Mock private MeterRegistry registry;

  @Mock private Counter missingKey;

  @Mock private Counter decryptionSuccess;

  @Mock private Counter decryptionFailure;

  @Mock private Counter keyLookUp;

  @Mock private Counter keyCreation;

  @Mock private Counter keyCreationAfterConflict;

  private MicrometerCryptoMetrics uut;

  @Test
  void countsFailuresByReasonAndPreservesTheUntaggedTotal() {
    var meters = new SimpleMeterRegistry();
    try {
      var total = meters.counter("cryptoshred.decryption.failure");
      var metrics = new MicrometerCryptoMetrics(meters);
      for (var reason : DecryptionFailureReason.values()) {
        metrics.notifyDecryptionFailure(reason);
        assertThat(
                meters
                    .get("cryptoshred.decryption.failure.by.reason")
                    .tag("reason", reason.name())
                    .counter()
                    .count())
            .isOne();
      }
      assertThat(total.count()).isEqualTo(DecryptionFailureReason.values().length);
      assertThat(meters.get("cryptoshred.decryption.failure").counters()).containsExactly(total);
      assertThat(meters.get("cryptoshred.decryption.success").counter().count()).isZero();
      assertThat(meters.get("cryptoshred.missing.key").counter().count()).isZero();
    } finally {
      meters.close();
    }
  }

  @Test
  void notifyMissingKey() throws Exception {
    uut =
        new MicrometerCryptoMetrics(
            registry,
            missingKey,
            decryptionSuccess,
            decryptionFailure,
            keyLookUp,
            keyCreation,
            keyCreationAfterConflict);

    uut.notifyMissingKey();
    verify(missingKey).increment();
    verifyNoMoreInteractions(missingKey);
    verifyNoInteractions(decryptionFailure, decryptionSuccess);
  }

  @Test
  void notifyDecryptionSuccess() throws Exception {
    uut =
        new MicrometerCryptoMetrics(
            registry,
            missingKey,
            decryptionSuccess,
            decryptionFailure,
            keyLookUp,
            keyCreation,
            keyCreationAfterConflict);

    uut.notifyDecryptionSuccess();
    verify(decryptionSuccess).increment();
    verifyNoMoreInteractions(decryptionSuccess);
    verifyNoInteractions(decryptionFailure, missingKey);
  }

  @Test
  void notifyKeyLookUp() throws Exception {
    uut =
        new MicrometerCryptoMetrics(
            registry,
            missingKey,
            decryptionSuccess,
            decryptionFailure,
            keyLookUp,
            keyCreation,
            keyCreationAfterConflict);

    uut.notifyKeyLookUp();
    verify(keyLookUp).increment();
    verifyNoMoreInteractions(keyLookUp);
  }

  @Test
  void notifyKeyCreation() throws Exception {
    uut =
        new MicrometerCryptoMetrics(
            registry,
            missingKey,
            decryptionSuccess,
            decryptionFailure,
            keyLookUp,
            keyCreation,
            keyCreationAfterConflict);

    uut.notifyKeyCreation();
    verify(keyCreation).increment();
    verifyNoMoreInteractions(keyCreation);
  }

  @Test
  void keyCreationAfterConflict() throws Exception {
    uut =
        new MicrometerCryptoMetrics(
            registry,
            missingKey,
            decryptionSuccess,
            decryptionFailure,
            keyLookUp,
            keyCreation,
            keyCreationAfterConflict);

    uut.notifyKeyCreationAfterConflict();
    verify(keyCreationAfterConflict).increment();
    verifyNoMoreInteractions(keyCreationAfterConflict);
  }

  @Test
  void timedCreateKey() throws Exception {
    uut =
        new MicrometerCryptoMetrics(
            registry,
            missingKey,
            decryptionSuccess,
            decryptionFailure,
            keyLookUp,
            keyCreation,
            keyCreationAfterConflict);

    Timer timer = mock(Timer.class);
    when(registry.timer("cryptoshred_create_key")).thenReturn(timer);
    when(timer.record(any(Supplier.class))).thenReturn(null);

    uut.timedCreateKey(() -> null);

    verify(timer).record(any(Supplier.class));
    verify(registry).timer("cryptoshred_create_key");
    verifyNoMoreInteractions(registry, timer);
  }

  @Test
  void timedFindKey() throws Exception {
    uut =
        new MicrometerCryptoMetrics(
            registry,
            missingKey,
            decryptionSuccess,
            decryptionFailure,
            keyLookUp,
            keyCreation,
            keyCreationAfterConflict);

    Timer timer = mock(Timer.class);
    when(registry.timer("cryptoshred_find_key")).thenReturn(timer);
    when(timer.record(any(Supplier.class))).thenReturn(null);

    uut.timedFindKey(() -> null);

    verify(timer).record(any(Supplier.class));
    verify(registry).timer("cryptoshred_find_key");
    verifyNoMoreInteractions(registry, timer);
  }
}
