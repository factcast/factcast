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
package org.factcast.core.store;

import static org.assertj.core.api.Assertions.*;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class CryptoKeyIdTest {
  @Test
  void requiresSubjectAndAlgorithm() {
    assertThatNullPointerException().isThrownBy(() -> new CryptoKeyId(null, "AES", 256));
    assertThatNullPointerException()
        .isThrownBy(() -> new CryptoKeyId(UUID.randomUUID(), null, 256));
  }

  @Test
  void acceptsInclusiveBoundariesWithoutChangingTheAlgorithm() {
    var subject = UUID.randomUUID();
    var longest = "aB" + "9".repeat(62);

    assertThat(new CryptoKeyId(subject, "Z", 1).algorithm()).isEqualTo("Z");
    assertThat(new CryptoKeyId(subject, longest, 65536).algorithm()).isEqualTo(longest);
  }

  @Test
  void rejectsMalformedAlgorithmIdentifiers() {
    var subject = UUID.randomUUID();
    for (String algorithm :
        new String[] {"", "1AES", "AES-CBC", "A B", "ÄES", "AES\n", "A".repeat(65)}) {
      assertThatIllegalArgumentException()
          .as("algorithm <%s>", algorithm)
          .isThrownBy(() -> new CryptoKeyId(subject, algorithm, 256));
    }
  }

  @Test
  void rejectsSizesOutsideTheSupportedRange() {
    var subject = UUID.randomUUID();
    for (int size : new int[] {-1, 0, 65537}) {
      assertThatIllegalArgumentException()
          .as("key size %s", size)
          .isThrownBy(() -> new CryptoKeyId(subject, "AES", size));
    }
  }

  @Test
  void identifiesKeysBySubjectAlgorithmAndSize() {
    UUID subject = UUID.randomUUID();
    var id = new CryptoKeyId(subject, "AES", 256);

    assertThat(id)
        .isEqualTo(new CryptoKeyId(subject, "AES", 256))
        .isNotEqualTo(new CryptoKeyId(UUID.randomUUID(), "AES", 256))
        .isNotEqualTo(new CryptoKeyId(subject, "Other", 256))
        .isNotEqualTo(new CryptoKeyId(subject, "AES", 128));
  }
}
