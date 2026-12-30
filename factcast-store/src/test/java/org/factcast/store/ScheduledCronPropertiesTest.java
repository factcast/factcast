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
package org.factcast.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Map;
import org.factcast.store.internal.check.IndexCheck;
import org.factcast.store.internal.tail.PGTailIndexManagerImpl;
import org.factcast.store.registry.ScheduledRegistryRefresher;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.scheduling.annotation.Scheduled;

/** Makes sure the cron expressions can be configured in kebab-case as well as in camelCase. */
class ScheduledCronPropertiesTest {

  private static final String CRON = "1 2 3 * * *";

  @ParameterizedTest
  @CsvSource({
    "index-check-cron, indexCheckCron",
    "tail-management-cron, tailManagementCron",
    "schema-store-refresh-cron, schemaStoreRefreshCron"
  })
  void resolvesBothNotations(String kebabCase, String camelCase) {
    Class<?> type =
        switch (kebabCase) {
          case "index-check-cron" -> IndexCheck.class;
          case "tail-management-cron" -> PGTailIndexManagerImpl.class;
          default -> ScheduledRegistryRefresher.class;
        };

    assertThat(resolveCron(type, kebabCase)).isEqualTo(CRON);
    assertThat(resolveCron(type, camelCase)).isEqualTo(CRON);
  }

  private static String resolveCron(Class<?> type, String property) {
    String cron =
        Arrays.stream(type.getDeclaredMethods())
            .filter(m -> m.isAnnotationPresent(Scheduled.class))
            .map(m -> m.getAnnotation(Scheduled.class).cron())
            .findFirst()
            .orElseThrow();

    StandardEnvironment env = new StandardEnvironment();
    env.getPropertySources()
        .addFirst(
            new MapPropertySource(
                "test",
                Map.of(StoreConfigurationProperties.PROPERTIES_PREFIX + "." + property, CRON)));
    ConfigurationPropertySources.attach(env);
    return env.resolvePlaceholders(cron);
  }
}
