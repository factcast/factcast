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
package org.factcast.factus.shred;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKey;
import org.factcast.shred.keys.CryptoKeyGenerator;
import org.factcast.shred.keys.CryptoKeyNotFoundAfterCreatingException;
import org.factcast.shred.keys.CryptoKeySize;

public class InMemCryptoKeyRepository implements CryptoKeyRepository {

  final Map<CryptoSubjectId, CryptoKey> keys = new HashMap<>();
  private final CryptoKeyGenerator keyGenerator;

  public InMemCryptoKeyRepository(CryptoKeyGenerator keyGenerator) {
    this.keyGenerator = keyGenerator;
  }

  @Override
  public synchronized Optional<CryptoKey> findKeyFor(
      CryptoSubjectId subjectId, CryptoAlgorithm algo, CryptoKeySize size) {
    return Optional.ofNullable(keys.get(subjectId));
  }

  @Override
  public synchronized CryptoKey getOrCreateKeyFor(
      CryptoSubjectId subjectId, CryptoAlgorithm algo, CryptoKeySize size)
      throws CryptoKeyNotFoundAfterCreatingException {
    Optional<CryptoKey> existingKey = findKeyFor(subjectId, algo, size);
    return existingKey.orElseGet(
        () -> {
          CryptoKey key;

          key = keyGenerator.generateKey(algo, size);
          keys.put(subjectId, key);
          return key;
        });
  }
}
