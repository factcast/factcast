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

import java.security.GeneralSecurityException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import lombok.NonNull;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoEngineException;
import org.factcast.shred.keys.CryptoKey;

public class JDKCryptoEngine extends AbstractCryptoEngine {

  private final Map<CryptoAlgorithm, String> exactCipherNames = createExactCipherMapping();

  private static Map<CryptoAlgorithm, String> createExactCipherMapping() {
    // initialize with known algorithms
    HashMap<CryptoAlgorithm, String> map = new HashMap<>();
    map.put(CryptoAlgorithm.AES_CBC, "AES/CBC/PKCS5PADDING");
    return Collections.unmodifiableMap(map);
  }

  public JDKCryptoEngine(@NonNull CryptoInitializationVector initVector) {
    this(initVector.getInitVector(), false);
  }

  public JDKCryptoEngine(String legacyInitVector, boolean useRandomInitVector) {
    super(legacyInitVector, useRandomInitVector);
  }

  @Override
  public byte[] decrypt(
      @NonNull CryptoAlgorithm algorithm,
      @NonNull CryptoKey key,
      @NonNull byte[] bytes,
      IvParameterSpec storedIv) {
    return process(
        Cipher.DECRYPT_MODE, algorithm, key, bytes, resolveInitVectorForDecryption(storedIv));
  }

  @Override
  public byte[] encrypt(
      @NonNull byte[] plaintext,
      @NonNull CryptoAlgorithm algorithm,
      @NonNull CryptoKey key,
      @NonNull IvParameterSpec iv) {
    return process(Cipher.ENCRYPT_MODE, algorithm, key, plaintext, iv);
  }

  private byte[] process(
      int mode, CryptoAlgorithm algorithm, CryptoKey key, byte[] input, IvParameterSpec iv) {
    try {
      Cipher cipher = Cipher.getInstance(exactCipherNames.get(algorithm));
      SecretKeySpec secret = new SecretKeySpec(key.getBytes(), algorithm.getId());
      cipher.init(mode, secret, iv);
      return cipher.doFinal(input);
    } catch (GeneralSecurityException e) {
      throw new CryptoEngineException(e);
    }
  }
}
