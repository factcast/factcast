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

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import javax.crypto.spec.IvParameterSpec;
import lombok.NonNull;
import lombok.Value;

@Value(staticConstructor = "of")
@SuppressWarnings("java:S3329") // for compatibility reasons
public class CryptoInitializationVector {
  @NonNull String initVector;

  public byte[] getBytes() {
    if (initVector.isEmpty()) throw new IllegalArgumentException("Empty initialization vector");
    // Match historical CryptoShred's character expansion before UTF-8 conversion.
    StringBuilder sb = new StringBuilder(initVector);
    while (sb.length() < 16) sb.append(initVector);

    byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
    // take the first 16 bytes
    return Arrays.copyOf(bytes, 16);
  }

  public IvParameterSpec getIvParameterSpec() {
    return new IvParameterSpec(getBytes());
  }
}
