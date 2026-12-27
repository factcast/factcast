/*
 * Copyright © 2017-2023 factcast.org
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

import io.micrometer.core.instrument.MeterRegistry;
import org.factcast.factus.shred.metrics.CryptoMetrics;
import org.factcast.factus.shred.micrometer.MicrometerCryptoMetrics;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@ConditionalOnClass(MicrometerCryptoMetricsConfiguration.class)
public class MicrometerAutoConfiguration {
  @Bean
  @ConditionalOnMissingBean(CryptoMetrics.class)
  public MicrometerCryptoMetrics micrometerCryptoMetrics(MeterRegistry reg) {
    return new MicrometerCryptoMetrics(reg);
  }
}
