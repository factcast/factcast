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
package org.factcast.factus.shred;

import java.security.SecureRandom;
import javax.crypto.spec.IvParameterSpec;
import lombok.NonNull;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKey;

public abstract class AbstractCryptoEngine implements CryptoEngine {
  private static final SecureRandom RANDOM = new SecureRandom();

  private final IvParameterSpec legacyIv;
  private final boolean useRandomInitVector;

  protected AbstractCryptoEngine(String legacyInitVector, boolean useRandomInitVector) {
    if (legacyInitVector == null || legacyInitVector.isEmpty()) {
      if (!useRandomInitVector) {
        throw new IllegalArgumentException("Fixed-IV mode requires an initialization vector.");
      }
      legacyIv = null;
    } else {
      legacyIv = CryptoInitializationVector.of(legacyInitVector).getIvParameterSpec();
    }
    this.useRandomInitVector = useRandomInitVector;
  }

  @Override
  public final IvParameterSpec getInitVectorForEncryption() {
    if (!useRandomInitVector) return legacyIv;
    byte[] iv = new byte[16];
    RANDOM.nextBytes(iv);
    return new IvParameterSpec(iv);
  }

  protected final IvParameterSpec resolveInitVectorForDecryption(IvParameterSpec storedIv) {
    if (storedIv != null) return storedIv;
    if (legacyIv == null) {
      throw new MissingLegacyInitVectorException();
    }
    return legacyIv;
  }

  @Override
  public abstract byte[] decrypt(
      CryptoAlgorithm algorithm, CryptoKey key, byte[] ciphertext, IvParameterSpec storedIv);

  @Override
  public abstract byte[] encrypt(
      byte[] plaintext, CryptoAlgorithm algorithm, CryptoKey key, IvParameterSpec iv);

  @Override
  public byte[] decrypt(
      @NonNull CryptoAlgorithm algorithm, @NonNull CryptoKey key, @NonNull byte[] ciphertext) {
    return decrypt(algorithm, key, ciphertext, null);
  }

  @Override
  public byte[] encrypt(
      @NonNull byte[] plaintext, @NonNull CryptoAlgorithm algorithm, @NonNull CryptoKey key) {
    // The old method returns ciphertext alone and cannot convey a generated IV to its caller.
    if (useRandomInitVector)
      throw new IllegalStateException("Random-IV encryption requires an explicit IV.");
    return encrypt(plaintext, algorithm, key, legacyIv);
  }
}
