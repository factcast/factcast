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

import javax.crypto.spec.IvParameterSpec;
import lombok.NonNull;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKey;

/**
 * Encapsulates the actual encryption / decryption using jdk or bouncy castle
 *
 * @author uwe
 */
public interface CryptoEngine {

  @NonNull
  byte[] decrypt(
      @NonNull CryptoAlgorithm algo, @NonNull CryptoKey cryptoKey, @NonNull byte[] bytes);

  @NonNull
  byte[] encrypt(
      @NonNull byte[] plaintext, @NonNull CryptoAlgorithm algorithm, @NonNull CryptoKey key);

  // Existing custom engines manage their own format and have no separate IV to serialize.
  default IvParameterSpec getInitVectorForEncryption() {
    return null;
  }

  default byte[] encrypt(
      byte[] plaintext, CryptoAlgorithm algorithm, CryptoKey key, IvParameterSpec iv) {
    if (iv != null) throw new UnsupportedOperationException("Engine does not support explicit IVs");
    return encrypt(plaintext, algorithm, key);
  }

  default byte[] decrypt(
      CryptoAlgorithm algorithm, CryptoKey key, byte[] ciphertext, IvParameterSpec iv) {
    if (iv != null) throw new UnsupportedOperationException("Engine does not support explicit IVs");
    return decrypt(algorithm, key, ciphertext);
  }
}
