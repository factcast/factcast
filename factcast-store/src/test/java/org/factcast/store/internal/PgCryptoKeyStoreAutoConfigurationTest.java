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
package org.factcast.store.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.core.store.ReadOnlyKeyStoreException;
import org.factcast.shred.keys.CryptoKeyGenerator;
import org.factcast.shred.keys.JDKCryptoKeyGenerator;
import org.factcast.store.CryptoKeyDataSource;
import org.factcast.store.StoreConfigurationProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.annotation.Configurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.util.ClassUtils;

class PgCryptoKeyStoreAutoConfigurationTest {
  private final DataSource facts = mock(DataSource.class);
  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(PgCryptoKeyStoreAutoConfiguration.class))
          .withBean(StoreConfigurationProperties.class, StoreConfigurationProperties::new)
          .withBean(DataSource.class, () -> facts)
          .withBean(JdbcTemplate.class, () -> new JdbcTemplate(facts));

  @Test
  void propertyDescriptionOmitsCredentialsAndConnectionUrl() {
    var properties =
        new KeyDatabaseProperties(
            "jdbc:postgresql://localhost/keys?password=url-secret", "keys", "configured-secret");

    assertThat(properties.toString()).doesNotContain("jdbc:", "url-secret", "configured-secret");
  }

  @Test
  void providesKeyGenerationWithoutTheClientEncryptionModule() {
    runner
        .withPropertyValues("spring.liquibase.enabled=false")
        .run(
            context -> {
              assertThat(
                      ClassUtils.isPresent(
                          "org.factcast.factus.shred.CryptoEngine", context.getClassLoader()))
                  .isFalse();
              assertThat(context.getBean(CryptoKeyGenerator.class))
                  .isInstanceOf(JDKCryptoKeyGenerator.class);
            });
  }

  @Test
  void sharesTheFactsPoolWhenNoKeyDatabaseIsConfigured() {
    runner
        .withPropertyValues("spring.liquibase.enabled=false")
        .run(
            context -> {
              assertThat(context).hasNotFailed().hasSingleBean(CryptoKeyStore.class);
              assertThat(context.getBean(CryptoKeyStore.class))
                  .isInstanceOf(PgCryptoKeyStore.class);
              assertThat(context.getBeansOfType(DataSource.class).values()).containsExactly(facts);
            });
  }

  @Test
  void dedicatedKeyPoolHasItsOwnTypeAndStaysOutOfPlainDataSourceInjection() {
    runner
        .withPropertyValues(
            "spring.liquibase.enabled=false",
            "factcast.store.key-database.url=jdbc:postgresql://localhost/keys")
        .withBean(DataSourceConsumer.class)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context.getBean("shredKeyDataSource"))
                  .isInstanceOf(CryptoKeyDataSource.class);
              // Plain DataSource injection still resolves to the fact database only.
              assertThat(context.getBean(DataSourceConsumer.class).dataSource()).isSameAs(facts);
              verifyNoInteractions(facts);
            });
  }

  @Test
  void closingTheContextClosesTheDedicatedKeyPool() {
    var pool = new AtomicReference<org.apache.tomcat.jdbc.pool.DataSource>();
    runner
        .withPropertyValues(
            "spring.liquibase.enabled=false",
            "factcast.store.key-database.url=jdbc:postgresql://localhost/keys")
        .run(
            context -> {
              var keys = context.getBean(CryptoKeyDataSource.class);
              var tomcat = (org.apache.tomcat.jdbc.pool.DataSource) keys.getTargetDataSource();
              // Start the pool without opening any connection.
              tomcat.setInitialSize(0);
              tomcat.setMinIdle(0);
              tomcat.createPool();
              pool.set(tomcat);
              assertThat(tomcat.getPool()).isNotNull();
            });
    assertThat(pool.get().getPool()).isNull();
  }

  record DataSourceConsumer(DataSource dataSource) {}

  record KeyDataSourceConsumer(CryptoKeyDataSource dataSource) {}

  @Test
  void dedicatedKeyPoolIsInjectableByTypeWithoutQualifier() {
    runner
        .withPropertyValues(
            "spring.liquibase.enabled=false",
            "factcast.store.key-database.url=jdbc:postgresql://localhost/keys")
        .withBean(KeyDataSourceConsumer.class)
        .run(
            context ->
                assertThat(context.getBean(KeyDataSourceConsumer.class).dataSource())
                    .isSameAs(context.getBean("shredKeyDataSource")));
  }

  @Test
  void isOrderedAfterBootsDataSourceAutoConfiguration() {
    assertThat(
            Configurations.getClasses(
                AutoConfigurations.of(
                    PgCryptoKeyStoreAutoConfiguration.class, DataSourceAutoConfiguration.class)))
        .containsExactly(
            DataSourceAutoConfiguration.class, PgCryptoKeyStoreAutoConfiguration.class);
  }

  @Test
  void bootStillCreatesTheFactDataSourceNextToTheDedicatedKeyPool() {
    // No DataSource bean of our own: Boot has to build the fact pool from spring.datasource.*.
    new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                PgCryptoKeyStoreAutoConfiguration.class,
                DataSourceAutoConfiguration.class,
                JdbcTemplateAutoConfiguration.class,
                DataSourceTransactionManagerAutoConfiguration.class))
        .withBean(StoreConfigurationProperties.class, StoreConfigurationProperties::new)
        .withBean(DataSourceConsumer.class)
        .withPropertyValues(
            "spring.liquibase.enabled=false",
            "spring.datasource.url=jdbc:postgresql://localhost/facts",
            "factcast.store.key-database.url=jdbc:postgresql://localhost/keys")
        .run(
            context -> {
              assertThat(context).hasNotFailed().hasBean("dataSource");
              var facts = context.getBean("dataSource", DataSource.class);
              var keys = context.getBean(CryptoKeyDataSource.class);
              assertThat(facts).isNotSameAs(keys).isNotInstanceOf(CryptoKeyDataSource.class);
              assertThat(context.getBean(DataSourceConsumer.class).dataSource()).isSameAs(facts);
              assertThat(context.getBean(JdbcTemplate.class).getDataSource()).isSameAs(facts);
              assertThat(context.getBean(JdbcTransactionManager.class).getDataSource())
                  .isSameAs(facts);
            });
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "tablename=legacy-keys",
        "table-name=legacy-keys",
        "tableName=legacy-keys",
        "tablename="
      })
  void configuredDynamoTablePreventsPostgresKeyMigrations(String setting) {
    runner
        .withPropertyValues("factcast.factus.cryptoshred.cloud.aws.dynamo." + setting)
        .run(
            context -> {
              assertThat(context).hasFailed();
              assertThat(context.getStartupFailure())
                  .rootCause()
                  .isInstanceOf(IllegalStateException.class)
                  .hasMessageContaining("factcast.factus.cryptoshred.cloud.aws.dynamo.tablename")
                  .hasMessageContaining("factcast-factus-shred-keys-dynamo");
              verifyNoInteractions(facts);
            });
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"spring.liquibase.enabled=false", "factcast.store.read-only-mode-enabled=true"})
  void configuredDynamoTablePreventsPostgresFallbackEvenWithoutMigrations(String property) {
    runner
        .withPropertyValues(
            property,
            "factcast.store.key-database.url=jdbc:postgresql://localhost/keys",
            "factcast.factus.cryptoshred.cloud.aws.dynamo.tablename=legacy-keys")
        .run(
            context -> {
              assertThat(context).hasFailed();
              assertThat(context.getStartupFailure())
                  .rootCause()
                  .hasMessageContaining("factcast-factus-shred-keys-dynamo");
              verifyNoInteractions(facts);
            });
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "url=",
        "url=false",
        "url=jdbc:mysql://localhost/keys",
        "username=keys",
        "password=secret"
      })
  void invalidSettingsNeverFallBackToFacts(String setting) {
    runner
        .withPropertyValues(
            "factcast.store.key-database." + setting, "spring.liquibase.enabled=false")
        .run(
            context -> {
              assertThat(context).hasFailed();
              assertThat(context.getStartupFailure())
                  .hasRootCauseMessage(
                      "factcast.store.key-database.url must be a PostgreSQL JDBC URL");
              verifyNoInteractions(facts);
            });
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"spring.liquibase.enabled=false", "factcast.store.read-only-mode-enabled=true"})
  void skipsKeyMigrationsWhenDatabaseInitializationIsDisabled(String property) {
    runner
        .withPropertyValues(
            property, "factcast.store.key-database.url=jdbc:postgresql://localhost/keys")
        .run(
            context -> {
              assertThat(context).hasNotFailed().hasSingleBean(CryptoKeyStore.class);
              assertThat(context)
                  .hasBean("shredKeyDataSource")
                  .doesNotHaveBean("shredKeyLiquibase");
              verifyNoInteractions(facts);
            });
  }

  interface StoreHealth {
    boolean ready();
  }

  record HealthCheck(StoreHealth store) {}

  interface CustomStore extends CryptoKeyStore {
    @Override
    byte[] getOrCreateKeyFor(CryptoKeyId id);

    String getOrCreateKeyFor(String name);
  }

  static final class ManagedStore implements CustomStore, StoreHealth, SmartLifecycle {
    private boolean running;

    @Override
    public void start() {
      running = true;
    }

    @Override
    public void stop() {
      running = false;
    }

    @Override
    public boolean isRunning() {
      return running;
    }

    @Override
    public boolean ready() {
      return running;
    }

    @Override
    public Optional<byte[]> findKeyFor(CryptoKeyId id) {
      if (!running) throw new IllegalStateException("Store has not started");
      return Optional.empty();
    }

    @Override
    public byte[] getOrCreateKeyFor(CryptoKeyId id) {
      throw new AssertionError("Read-only calls must never reach the writer");
    }

    @Override
    public String getOrCreateKeyFor(String name) {
      return name;
    }
  }

  @Test
  void readOnlyStoreReceivesSpringLifecycleCallbacks() {
    var store = new ManagedStore();
    runner
        .withPropertyValues("factcast.store.read-only-mode-enabled=true")
        .withBean(ManagedStore.class, () -> store)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(store.isRunning()).isTrue();
              var id = new CryptoKeyId(UUID.randomUUID(), "AES", 256);
              assertThat(context.getBean(CryptoKeyStore.class).findKeyFor(id)).isEmpty();
            });
    assertThat(store.isRunning()).isFalse();
  }

  @Test
  void readOnlyStorePreservesAdditionalInterfacesAndOnlyInterceptsTheKeyOperation() {
    runner
        .withPropertyValues("factcast.store.read-only-mode-enabled=true")
        .withBean(ManagedStore.class, ManagedStore::new)
        .withBean(HealthCheck.class)
        .run(
            context -> {
              assertThat(context).hasNotFailed().hasSingleBean(CryptoKeyStore.class);
              var reader = context.getBean(CustomStore.class);
              var health = context.getBean(HealthCheck.class).store();
              assertThat(health).isSameAs(reader);
              assertThat(health.ready()).isTrue();
              assertThat(reader.getOrCreateKeyFor("other")).isEqualTo("other");
              var id = new CryptoKeyId(UUID.randomUUID(), "AES", 256);
              assertThatThrownBy(() -> reader.getOrCreateKeyFor(id))
                  .isInstanceOf(ReadOnlyKeyStoreException.class);
            });
  }

  @Test
  void readOnlyCustomStoreOnlyReceivesLookups() {
    var custom = mock(CryptoKeyStore.class);
    var id = new CryptoKeyId(UUID.randomUUID(), "AES", 256);
    var existing = new byte[32];
    when(custom.findKeyFor(id)).thenReturn(Optional.of(existing), Optional.empty());

    runner
        .withPropertyValues("factcast.store.read-only-mode-enabled=true")
        .withBean(CryptoKeyStore.class, () -> custom)
        .run(
            context -> {
              assertThat(context).hasSingleBean(CryptoKeyStore.class);
              var reader = context.getBean(CryptoKeyStore.class);
              assertThat(reader.getOrCreateKeyFor(id)).containsExactly(existing);
              assertThatThrownBy(() -> reader.getOrCreateKeyFor(id))
                  .isInstanceOf(ReadOnlyKeyStoreException.class)
                  .hasMessageContaining("read-only");
              verify(custom, times(2)).findKeyFor(id);
              verify(custom, never()).getOrCreateKeyFor(any());
              verifyNoInteractions(facts);
            });
  }

  @Test
  void customStoreDoesNotCreateAnotherPoolOrRunKeyMigrations() {
    var custom = mock(CryptoKeyStore.class);
    runner
        .withPropertyValues(
            "factcast.store.key-database.url=jdbc:postgresql://localhost/keys",
            "factcast.factus.cryptoshred.cloud.aws.dynamo.tablename=legacy-keys")
        .withBean(CryptoKeyStore.class, () -> custom)
        .run(
            context -> {
              assertThat(context).hasNotFailed().doesNotHaveBean("shredKeyDataSource");
              assertThat(context).doesNotHaveBean("shredKeyLiquibase");
              assertThat(context.getBean(CryptoKeyStore.class)).isSameAs(custom);
              verifyNoInteractions(facts);
            });
  }
}
