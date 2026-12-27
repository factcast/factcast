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
package org.factcast.factus.shred.spring.boot.autoconfiguration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "factcast.factus.cryptoshred")
public record CryptoShredProperties(
    @DefaultValue Grpc grpc,
    String legacyInitVector,
    // Null means the legacy setting still applies. An explicit false must override it.
    Boolean useRandomInitVector) {

  @Override
  public String toString() {
    return "CryptoShredProperties[grpc="
        + grpc
        + ", useRandomInitVector="
        + useRandomInitVector
        + "]";
  }

  public record Grpc(boolean enabled) {}

  @ConfigurationProperties(prefix = "cryptoshred")
  public record Legacy(String initVector, boolean useRandomInitVector) {
    @Override
    public String toString() {
      return "Legacy[useRandomInitVector=" + useRandomInitVector + "]";
    }
  }
}
