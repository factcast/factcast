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
package org.factcast.factus.shred.keys;

import java.util.Optional;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.factus.shred.CryptoAlgorithm;
import org.factcast.factus.shred.CryptoSubjectId;

@RequiredArgsConstructor
public final class FactStoreCryptoKeyRepository implements CryptoKeyRepository {

  @NonNull private final CryptoKeyStore store;

  @Override
  public Optional<CryptoKey> findKeyFor(
      @NonNull CryptoSubjectId subjectId,
      @NonNull CryptoAlgorithm algo,
      @NonNull CryptoKeySize size) {
    return store
        .findKeyFor(subjectId.getId(), algo.getId(), size.asInt())
        .map(CryptoKey::fromBytes);
  }

  @Override
  public CryptoKey getOrCreateKeyFor(
      @NonNull CryptoSubjectId subjectId,
      @NonNull CryptoAlgorithm algo,
      @NonNull CryptoKeySize size) {
    return CryptoKey.fromBytes(
        store.getOrCreateKeyFor(subjectId.getId(), algo.getId(), size.asInt()));
  }
}
