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
package org.factcast.store.internal;

import java.util.Optional;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.factcast.core.store.CorruptCryptoKeyException;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKeyGenerator;
import org.factcast.shred.keys.CryptoKeySize;
import org.factcast.shred.metrics.CryptoMetrics;
import org.springframework.jdbc.core.JdbcTemplate;

@RequiredArgsConstructor
final class PgCryptoKeyStore implements CryptoKeyStore {
  private final JdbcTemplate jdbc;
  private final CryptoKeyGenerator generator;
  private final CryptoMetrics metrics;

  @Override
  public Optional<byte[]> findKeyFor(@NonNull CryptoKeyId id) {
    metrics.notifyKeyLookUp();
    return metrics.timedFindKey(
        () ->
            jdbc.query(
                """
                SELECT key_bytes FROM shred_key
                WHERE subject_id = ? AND algorithm = ? AND key_size_bits = ?
                """,
                rs -> {
                  if (!rs.next()) return Optional.empty();
                  byte[] bytes = rs.getBytes(1);
                  if (bytes == null || bytes.length == 0) throw new CorruptCryptoKeyException();
                  return Optional.of(bytes);
                },
                id.subjectId(),
                id.algorithm(),
                id.keySizeBits()));
  }

  @Override
  public byte[] getOrCreateKeyFor(@NonNull CryptoKeyId id) {
    return findKeyFor(id).orElseGet(() -> create(id));
  }

  private byte[] create(CryptoKeyId id) {
    byte[] candidate =
        generator
            .generateKey(CryptoAlgorithm.of(id.algorithm()), CryptoKeySize.of(id.keySizeBits()))
            .getBytes();
    if (candidate.length == 0) throw new CorruptCryptoKeyException();
    int inserted =
        metrics.timedCreateKey(
            () ->
                jdbc.update(
                    """
                    INSERT INTO shred_key (subject_id, algorithm, key_size_bits, key_bytes)
                    VALUES (?, ?, ?, ?) ON CONFLICT (subject_id, algorithm, key_size_bits) DO NOTHING
                    """,
                    id.subjectId(),
                    id.algorithm(),
                    id.keySizeBits(),
                    candidate));
    if (inserted == 1) {
      metrics.notifyKeyCreation();
      return candidate;
    }

    // A competing insert can commit after our statement snapshot. Read its key in a new statement.
    metrics.notifyKeyCreationAfterConflict();
    return findKeyFor(id)
        .orElseThrow(
            () -> new IllegalStateException("Concurrent key creation followed by deletion"));
  }
}
