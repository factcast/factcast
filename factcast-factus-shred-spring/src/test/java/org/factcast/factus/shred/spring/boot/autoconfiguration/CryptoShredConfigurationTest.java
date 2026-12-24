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

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

import java.util.HashMap;
import java.util.Map;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.factus.shred.CryptoEngine;
import org.factcast.factus.shred.CryptoInitializationVector;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

class CryptoShredConfigurationTest {

  @Test
  void defaultsToTheSharedIvForLegacyReaders() {
    assertFixedIv(Map.of());
  }

  @Test
  void nativeLegacyIvTakesPrecedenceOverTheCryptoShredFallback() {
    try (var context =
        clientContext(
            Map.of(
                "factcast.factus.cryptoshred.legacyInitVector", "native-iv",
                "cryptoshred.initVector", "fallback-iv"))) {
      assertThat(context.getBean(CryptoEngine.class).getInitVectorForEncryption().getIV())
          .containsExactly(CryptoInitializationVector.of("native-iv").getBytes());
    }
  }

  @Test
  void propertyDescriptionsOmitBothInitializationVectors() {
    try (var context =
        clientContext(
            Map.of(
                "factcast.factus.cryptoshred.legacyInitVector", "native-iv",
                "cryptoshred.initVector", "fallback-iv"))) {
      var properties = context.getBean(CryptoShredProperties.class);
      var legacy = context.getBean(CryptoShredProperties.Legacy.class);
      assertThat(properties.legacyInitVector()).isEqualTo("native-iv");
      assertThat(legacy.initVector()).isEqualTo("fallback-iv");
      assertThat(properties.toString()).doesNotContain("native-iv");
      assertThat(legacy.toString()).doesNotContain("fallback-iv");
    }
  }

  @Test
  void defaultFixedModeRequiresTheOriginalIv() {
    assertThatThrownBy(() -> clientContext(Map.of()))
        .hasRootCauseInstanceOf(CryptoShredConfiguration.CryptoPropertyMissingException.class)
        .hasStackTraceContaining("factcast.factus.cryptoshred.legacyInitVector");
  }

  @Test
  void explicitRandomModeNeedsNoConfiguredIv() {
    try (var context =
        clientContext(Map.of("factcast.factus.cryptoshred.useRandomInitVector", "true"))) {
      var engine = context.getBean(CryptoEngine.class);
      byte[] first = engine.getInitVectorForEncryption().getIV();
      assertThat(first).hasSize(16).isNotEqualTo(engine.getInitVectorForEncryption().getIV());
    }
  }

  @Test
  void legacyRandomModeAppliesWhenNativeSettingIsAbsent() {
    try (var context = clientContext(Map.of("cryptoshred.useRandomInitVector", "true"))) {
      assertThat(context.getBean(CryptoEngine.class).getInitVectorForEncryption().getIV())
          .hasSize(16);
    }
  }

  @Test
  void legacyPropertyCanDisableRandomIvs() {
    assertFixedIv(Map.of("cryptoshred.useRandomInitVector", "false"));
  }

  @Test
  void factcastPropertyOverridesTheLegacySetting() {
    assertFixedIv(
        Map.of(
            "factcast.factus.cryptoshred.useRandomInitVector", "false",
            "cryptoshred.useRandomInitVector", "true"));
  }

  private void assertFixedIv(Map<String, Object> properties) {
    var settings = new HashMap<>(properties);
    settings.put("cryptoshred.initVector", "test-fixture-iv");
    try (var context = clientContext(settings)) {
      var engine = context.getBean(CryptoEngine.class);
      assertThat(engine.getInitVectorForEncryption().getIV())
          .containsExactly(CryptoInitializationVector.of("test-fixture-iv").getBytes());
    }
  }

  private AnnotationConfigApplicationContext clientContext(Map<String, Object> properties) {
    var context = new AnnotationConfigApplicationContext();
    var sources = context.getEnvironment().getPropertySources();
    sources.addFirst(new MapPropertySource("test", properties));
    context.registerBean(CryptoKeyStore.class, () -> mock(CryptoKeyStore.class));
    context.register(CryptoShredAutoConfiguration.class);
    context.refresh();
    return context;
  }
}
