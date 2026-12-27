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

import java.util.Optional;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyOperations;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKey;
import org.factcast.shred.keys.CryptoKeySize;

@Slf4j
@RequiredArgsConstructor
public final class FactStoreCryptoKeyRepository implements CryptoKeyRepository {

  @NonNull private final CryptoKeyOperations store;

  @Override
  public Optional<CryptoKey> findKeyFor(
      @NonNull CryptoSubjectId subjectId,
      @NonNull CryptoAlgorithm algo,
      @NonNull CryptoKeySize size) {
    var key = store.findKeyFor(keyId(subjectId, algo, size));
    log.trace("Crypto key lookup: {}", key.isPresent() ? "found" : "missing");
    return key.map(CryptoKey::fromBytes);
  }

  @Override
  public CryptoKey getOrCreateKeyFor(
      @NonNull CryptoSubjectId subjectId,
      @NonNull CryptoAlgorithm algo,
      @NonNull CryptoKeySize size) {
    var key = CryptoKey.fromBytes(store.getOrCreateKeyFor(keyId(subjectId, algo, size)));
    log.trace("Crypto key get-or-create succeeded");
    return key;
  }

  private static CryptoKeyId keyId(
      CryptoSubjectId subjectId, CryptoAlgorithm algo, CryptoKeySize size) {
    return new CryptoKeyId(subjectId.getId(), algo.getId(), size.asInt());
  }
}
