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
package org.factcast.factus.shred.micrometer;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.factcast.shred.metrics.CryptoMetrics;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class CryptoMetricsAutoConfigurationTest {
  @Test
  void leavesTheNoOpFallbackToTheStoreWhenThereIsNoRegistry() {
    try (var context =
        new AnnotationConfigApplicationContext(CryptoMetricsAutoConfiguration.class)) {
      assertThat(context.getBeansOfType(CryptoMetrics.class)).isEmpty();
    }
  }

  @Test
  void preservesApplicationMetricsWhenARegistryIsAvailable() {
    try (var context = new AnnotationConfigApplicationContext()) {
      var custom = new CryptoMetrics.Base() {};
      context.registerBean(CryptoMetrics.class, () -> custom);
      context.registerBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new);
      context.register(CryptoMetricsAutoConfiguration.class);
      context.refresh();

      assertThat(context.getBean(CryptoMetrics.class)).isSameAs(custom);
      assertThat(context.getBean(SimpleMeterRegistry.class).getMeters()).isEmpty();
    }
  }
}
