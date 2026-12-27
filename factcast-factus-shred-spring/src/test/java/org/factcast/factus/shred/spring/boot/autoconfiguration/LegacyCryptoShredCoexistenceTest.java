/*
 * Copyright © 2017-2024 factcast.org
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import eu.prismacapacity.cryptoshred.core.keys.CryptoKeyRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.factus.shred.CryptoEngine;
import org.factcast.factus.shred.CryptoModule;
import org.factcast.factus.shred.FactStoreCryptoKeyRepository;
import org.factcast.factus.shred.micrometer.CryptoMetricsAutoConfiguration;
import org.factcast.shred.keys.CryptoKeyGenerator;
import org.factcast.shred.metrics.CryptoMetrics;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

class LegacyCryptoShredCoexistenceTest {

  @ImportAutoConfiguration({
    CryptoShredAutoConfiguration.class,
    CryptoMetricsAutoConfiguration.class,
    eu.prismacapacity.cryptoshred.spring.boot.autoconfiguration.CryptoShredAutoConfiguration.class,
    eu.prismacapacity.cryptoshred.spring.boot.autoconfiguration.MicrometerAutoConfiguration.class
  })
  static class BothStarters {}

  @Test
  void bothStartersRegisterTheirBeansWithoutOverriding() {
    try (var context = new AnnotationConfigApplicationContext()) {
      context.setAllowBeanDefinitionOverriding(false);
      context
          .getEnvironment()
          .getPropertySources()
          .addFirst(
              new MapPropertySource("test", Map.of("cryptoshred.initVector", "test-fixture-iv")));
      context.registerBean(
          "cryptoKeyRepository", CryptoKeyRepository.class, () -> mock(CryptoKeyRepository.class));
      var generator = mock(CryptoKeyGenerator.class);
      context.registerBean(CryptoKeyGenerator.class, () -> generator);
      context.registerBean(CryptoKeyStore.class, () -> mock(CryptoKeyStore.class));
      context.registerBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new);
      context.register(BothStarters.class);
      context.refresh();

      assertThat(context.getBean(CryptoKeyGenerator.class)).isSameAs(generator);
      assertThat(context.getBean("factcastCryptoModule")).isInstanceOf(CryptoModule.class);
      assertThat(context.getBean("factcastCryptoEngine")).isInstanceOf(CryptoEngine.class);
      assertThat(context.getBean("factcastCryptoKeyRepository"))
          .isInstanceOf(FactStoreCryptoKeyRepository.class);
      assertThat(context.getBean("factcastMicrometerCryptoMetrics"))
          .isInstanceOf(CryptoMetrics.class);
      assertThat(context.getBean("cryptoModule"))
          .isInstanceOf(eu.prismacapacity.cryptoshred.core.CryptoModule.class);
      assertThat(context.getBean("cryptoEngine"))
          .isInstanceOf(eu.prismacapacity.cryptoshred.core.CryptoEngine.class);
      assertThat(context.getBean("cryptoKeyRepository")).isInstanceOf(CryptoKeyRepository.class);
      assertThat(context.getBean("micrometerCryptoMetrics"))
          .isInstanceOf(eu.prismacapacity.cryptoshred.core.metrics.CryptoMetrics.class);
    }
  }
}
