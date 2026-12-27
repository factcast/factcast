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
package org.factcast.spring.boot.autoconfigure.store;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.annotation.Configurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;

class PgFactStoreAutoConfigurationTest {

  // The offload pool is a fallback DataSource bean. Registered first, it would make Boot skip the
  // fact DataSource.
  @Test
  void isOrderedAfterBootsDataSourceAutoConfiguration() {
    assertThat(
            Configurations.getClasses(
                AutoConfigurations.of(
                    PgFactStoreAutoConfiguration.class, DataSourceAutoConfiguration.class)))
        .containsExactly(DataSourceAutoConfiguration.class, PgFactStoreAutoConfiguration.class);
  }
}
