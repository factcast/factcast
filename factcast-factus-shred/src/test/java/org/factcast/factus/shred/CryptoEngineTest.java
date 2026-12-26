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

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import javax.crypto.spec.IvParameterSpec;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKey;
import org.factcast.shred.keys.CryptoKeySize;
import org.factcast.shred.keys.JDKCryptoKeyGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class CryptoEngineTest {

  static final CryptoAlgorithm ALGO = CryptoAlgorithm.AES_CBC;
  static final CryptoKey KEY = new JDKCryptoKeyGenerator().generateKey(ALGO, CryptoKeySize.BIT_256);
  static final byte[] PLAIN = "secret".getBytes(StandardCharsets.UTF_8);

  @Nested
  class LegacyEngineDefaults {
    // An engine written against the original interface: no IV support.
    final CryptoEngine uut =
        new CryptoEngine() {
          @Override
          public byte[] decrypt(CryptoAlgorithm algo, CryptoKey cryptoKey, byte[] bytes) {
            return bytes.clone();
          }

          @Override
          public byte[] encrypt(byte[] plaintext, CryptoAlgorithm algorithm, CryptoKey key) {
            return plaintext.clone();
          }
        };

    final IvParameterSpec iv = new IvParameterSpec(new byte[16]);

    @Test
    void providesNoInitVector() {
      assertNull(uut.getInitVectorForEncryption());
    }

    @Test
    void delegatesWithoutInitVector() {
      assertArrayEquals(PLAIN, uut.encrypt(PLAIN, ALGO, KEY, null));
      assertArrayEquals(PLAIN, uut.decrypt(ALGO, KEY, PLAIN, null));
    }

    @Test
    void rejectsExplicitInitVector() {
      assertThrows(UnsupportedOperationException.class, () -> uut.encrypt(PLAIN, ALGO, KEY, iv));
      assertThrows(UnsupportedOperationException.class, () -> uut.decrypt(ALGO, KEY, PLAIN, iv));
    }
  }

  @Nested
  class AbstractEngineLegacyMethods {

    @Test
    void fixedInitVectorRoundtripsThroughLegacyMethods() {
      var uut = new JDKCryptoEngine(CryptoInitializationVector.of("mysecret"));

      byte[] encrypted = uut.encrypt(PLAIN, ALGO, KEY);

      assertArrayEquals(encrypted, uut.encrypt(PLAIN, ALGO, KEY, uut.getInitVectorForEncryption()));
      assertArrayEquals(PLAIN, uut.decrypt(ALGO, KEY, encrypted));
    }

    @Test
    void randomInitVectorRejectsLegacyEncryption() {
      var uut = new JDKCryptoEngine("mysecret", true);

      assertThrows(IllegalStateException.class, () -> uut.encrypt(PLAIN, ALGO, KEY));
    }

    @Test
    void legacyDecryptionFallsBackToLegacyInitVector() {
      var fixed = new JDKCryptoEngine(CryptoInitializationVector.of("mysecret"));
      var random = new JDKCryptoEngine("mysecret", true);

      byte[] legacyCiphertext = fixed.encrypt(PLAIN, ALGO, KEY);

      assertArrayEquals(PLAIN, random.decrypt(ALGO, KEY, legacyCiphertext));
    }

    @Test
    void legacyDecryptionWithoutConfiguredInitVectorFails() {
      var uut = new JDKCryptoEngine(null, true);

      assertThrows(MissingLegacyInitVectorException.class, () -> uut.decrypt(ALGO, KEY, PLAIN));
    }
  }
}
