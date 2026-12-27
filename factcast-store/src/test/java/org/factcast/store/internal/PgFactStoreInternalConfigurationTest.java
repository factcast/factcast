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
package org.factcast.store.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.google.common.eventbus.EventBus;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.factcast.store.OffloadDataSource;
import org.factcast.store.StoreConfigurationProperties;
import org.factcast.store.internal.filter.blacklist.Blacklist;
import org.factcast.store.internal.filter.blacklist.BlacklistConfigurationProperties;
import org.factcast.store.internal.filter.blacklist.BlacklistDataProvider;
import org.factcast.store.internal.logsuppression.DefaultLogSuppression;
import org.factcast.store.internal.logsuppression.LogSuppression;
import org.factcast.store.internal.logsuppression.NopLogSuppression;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;

class PgFactStoreInternalConfigurationTest {

  @Nested
  class OffloadConfiguration {

    private static final String OFFLOAD_URL = "jdbc:postgresql://localhost:5432/factcast-offload";

    private final ApplicationContextRunner contextRunner =
        new ApplicationContextRunner().withUserConfiguration(OffloadTestConfiguration.class);

    @Test
    void testLogSuppressionBean() {
      PgFactStoreInternalConfiguration config = new PgFactStoreInternalConfiguration();
      StoreConfigurationProperties props = new StoreConfigurationProperties();

      // Disabled
      props.getLogSuppression().setEnabled(false);
      LogSuppression disabled = config.logSuppression(props);
      assertThat(disabled).isInstanceOf(NopLogSuppression.class);

      // Enabled
      props.getLogSuppression().setEnabled(true);
      LogSuppression enabled = config.logSuppression(props);
      assertThat(enabled).isInstanceOf(DefaultLogSuppression.class);
    }

    @Test
    void offloadUrlAloneDoesNotEnableOffloading() {
      contextRunner
          .withPropertyValues("factcast.store.offload.url=" + OFFLOAD_URL)
          .run(context -> assertThat(context).doesNotHaveBean(OffloadDataSource.class));
    }

    @Test
    void explicitlyDisabledOffloadingDoesNotCreateOffloadDataSource() {
      contextRunner
          .withPropertyValues(
              "factcast.store.offload.enabled=false", "factcast.store.offload.url=" + OFFLOAD_URL)
          .run(context -> assertThat(context).doesNotHaveBean(OffloadDataSource.class));
    }

    @Test
    void enabledOffloadingCreatesOffloadDataSource() {
      contextRunner
          .withPropertyValues(
              "factcast.store.offload.enabled=true", "factcast.store.offload.url=" + OFFLOAD_URL)
          .run(context -> assertThat(context).hasSingleBean(OffloadDataSource.class));
    }

    @Test
    void closingTheContextClosesTheOffloadPool() {
      var pool = new AtomicReference<org.apache.tomcat.jdbc.pool.DataSource>();
      contextRunner
          .withPropertyValues(
              "factcast.store.offload.enabled=true", "factcast.store.offload.url=" + OFFLOAD_URL)
          .run(
              context -> {
                var offload = context.getBean(OffloadDataSource.class);
                var tomcat = (org.apache.tomcat.jdbc.pool.DataSource) offload.getTargetDataSource();
                // Start the pool without opening any connection.
                tomcat.setInitialSize(0);
                tomcat.setMinIdle(0);
                tomcat.createPool();
                pool.set(tomcat);
                assertThat(tomcat.getPool()).isNotNull();
              });
      assertThat(pool.get().getPool()).isNull();
    }

    @Test
    void applicationDataSourceStaysTheOnlyCandidateForPlainInjectionAndBootsJdbcSupport() {
      DataSource facts = mock(DataSource.class);
      contextRunner
          .withConfiguration(
              AutoConfigurations.of(
                  DataSourceAutoConfiguration.class,
                  JdbcTemplateAutoConfiguration.class,
                  DataSourceTransactionManagerAutoConfiguration.class))
          .withBean("dataSource", DataSource.class, () -> facts)
          .withBean(DataSourceConsumer.class)
          .withBean(OffloadConsumer.class)
          .withPropertyValues(
              "factcast.store.offload.enabled=true", "factcast.store.offload.url=" + OFFLOAD_URL)
          .run(
              context -> {
                assertThat(context).hasNotFailed();
                var offload = context.getBean(OffloadDataSource.class);
                assertThat(context.getBean(DataSourceConsumer.class).dataSource()).isSameAs(facts);
                assertThat(context.getBean(OffloadConsumer.class).dataSource()).isSameAs(offload);
                assertThat(context.getBean(JdbcTemplate.class).getDataSource()).isSameAs(facts);
                assertThat(context.getBean(JdbcTransactionManager.class).getDataSource())
                    .isSameAs(facts);
              });
    }

    record DataSourceConsumer(DataSource dataSource) {}

    record OffloadConsumer(OffloadDataSource dataSource) {}

    @Test
    void enabledOffloadingRequiresUrl() {
      contextRunner
          .withPropertyValues("factcast.store.offload.enabled=true")
          .run(
              context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(
                        "factcast.store.offload.url must be configured when "
                            + "factcast.store.offload.enabled=true");
              });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(StoreConfigurationProperties.class)
    @Import(PgFactStoreInternalConfiguration.OffloadConfiguration.class)
    static class OffloadTestConfiguration {}
  }

  @Nested
  class ExclusionConfiguration {
    private final ApplicationContextRunner blacklistContextRunner =
        new ApplicationContextRunner()
            .withUserConfiguration(
                PgFactStoreInternalConfiguration.BlacklistProviderConfiguration.class)
            .withBean(Blacklist.class, Blacklist::new)
            .withBean(EventBus.class, () -> mock(EventBus.class))
            .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
            .withBean(
                BlacklistConfigurationProperties.class, BlacklistConfigurationProperties::new);

    @Test
    void blacklistProviderCreatedByDefault() {
      blacklistContextRunner.run(
          context -> assertThat(context).hasSingleBean(BlacklistDataProvider.class));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void internalExclusionPreventsBlacklistProvider(boolean enabled) {
      blacklistContextRunner
          .withPropertyValues("factcast.store.internal-exclusion-enabled=" + enabled)
          .run(
              context -> {
                if (enabled) {
                  assertThat(context).doesNotHaveBean(BlacklistDataProvider.class);
                } else {
                  assertThat(context).hasSingleBean(BlacklistDataProvider.class);
                }
              });
    }

    @Test
    void internalExclusionPreventsBlacklistProviderWithCamelCaseProperty() {
      blacklistContextRunner
          .withPropertyValues("factcast.store.internalExclusionEnabled=true")
          .run(context -> assertThat(context).doesNotHaveBean(BlacklistDataProvider.class));
    }
  }
}
