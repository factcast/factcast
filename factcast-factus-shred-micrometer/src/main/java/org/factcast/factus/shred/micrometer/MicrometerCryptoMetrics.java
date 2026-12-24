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

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.NonNull;
import org.factcast.shred.metrics.CryptoMetrics;
import org.factcast.shred.metrics.DecryptionFailureReason;
import org.factcast.shred.metrics.MetricsCallable;

@AllArgsConstructor(access = AccessLevel.PROTECTED)
public class MicrometerCryptoMetrics implements CryptoMetrics {

  private final MeterRegistry registry;
  @NonNull private final Counter missingKey;
  @NonNull private final Counter decryptionSuccess;
  @NonNull private final Counter decryptionFailure;
  @NonNull private final Counter keyLookUp;
  @NonNull private final Counter keyCreation;
  @NonNull private final Counter keyCreationAfterConflict;

  public MicrometerCryptoMetrics(@NonNull MeterRegistry reg) {
    this.registry = reg;
    missingKey = reg.counter("cryptoshred.missing.key");
    decryptionSuccess = reg.counter("cryptoshred.decryption.success");
    decryptionFailure = reg.counter("cryptoshred.decryption.failure");
    keyLookUp = reg.counter("cryptoshred.key.lookup");
    keyCreation = reg.counter("cryptoshred.key.creation");
    keyCreationAfterConflict = reg.counter("cryptoshred.key.creation.after.conflict");
  }

  @Override
  public void notifyMissingKey() {
    missingKey.increment();
  }

  @Override
  public void notifyDecryptionSuccess() {
    decryptionSuccess.increment();
  }

  @Override
  public void notifyDecryptionFailure(@NonNull DecryptionFailureReason reason) {
    // Keep the untagged counter compatible with legacy CryptoShred in a shared registry.
    decryptionFailure.increment();
    registry
        .counter("cryptoshred.decryption.failure.by.reason", "reason", reason.name())
        .increment();
  }

  @Override
  public void notifyKeyLookUp() {
    keyLookUp.increment();
  }

  @Override
  public void notifyKeyCreation() {
    keyCreation.increment();
  }

  private <T> T timed(String timerName, MetricsCallable<T> fn) {
    return registry.timer(timerName).record(fn::call);
  }

  @Override
  public <T> T timedCreateKey(MetricsCallable<T> fn) {
    return timed("cryptoshred_create_key", fn);
  }

  @Override
  public <T> T timedFindKey(MetricsCallable<T> fn) {
    return timed("cryptoshred_find_key", fn);
  }

  @Override
  public void notifyKeyCreationAfterConflict() {
    keyCreationAfterConflict.increment();
  }
}
