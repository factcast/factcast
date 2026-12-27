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
package org.factcast.factus.shred.keys.test;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import lombok.*;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.factus.shred.*;
import org.factcast.factus.shred.keys.*;
import org.factcast.factus.shred.metrics.CryptoMetrics;

@RequiredArgsConstructor
public class TestCryptoKeyRepository implements CryptoKeyStore {
  @NonNull private final CryptoEngine engine;

  @NonNull private final CryptoMetrics metrics;

  @NonNull private final Map<LookupKey, byte[]> keyMap = new ConcurrentHashMap<>();

  @Override
  public Optional<byte[]> findKeyFor(
      @NonNull UUID subjectId, @NonNull String algorithm, int keySizeBits) {
    metrics.notifyKeyLookUp();
    return Optional.ofNullable(
        metrics.timedFindKey(() -> keyMap.get(new LookupKey(subjectId, algorithm, keySizeBits))));
  }

  @Override
  public byte[] getOrCreateKeyFor(
      @NonNull UUID subjectId, @NonNull String algorithm, int keySizeBits) {
    LookupKey lookupKey = new LookupKey(subjectId, algorithm, keySizeBits);
    return keyMap.computeIfAbsent(lookupKey, this::createCryptoKey);
  }

  record LookupKey(@NonNull UUID subjectId, @NonNull String algorithm, @NonNull int size) {}

  private byte[] createCryptoKey(LookupKey lookupKey) {
    metrics.notifyKeyCreation();
    return engine
        .generateKey(CryptoAlgorithm.of(lookupKey.algorithm()), CryptoKeySize.of(lookupKey.size()))
        .getBytes();
  }
}
