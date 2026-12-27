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

import jakarta.annotation.Nullable;
import javax.sql.DataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.shred.keys.CryptoKeyGenerator;
import org.factcast.shred.keys.JDKCryptoKeyGenerator;
import org.factcast.shred.metrics.CryptoMetrics;
import org.factcast.store.CryptoKeyDataSource;
import org.factcast.store.IsReadAndWriteEnv;
import org.factcast.store.IsReadOnlyEnv;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Fallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.Assert;

// After Boot's DataSource configuration: the fallback key pool must not make it back off.
@AutoConfiguration(
    afterName = {
      "org.factcast.factus.shred.keys.dynamo.DynamoCryptoKeyStoreAutoConfiguration",
      "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration"
    },
    beforeName =
        "org.factcast.factus.shred.spring.boot.autoconfiguration.CryptoShredAutoConfiguration")
public class PgCryptoKeyStoreAutoConfiguration {

  // Decorate the selected backend before either PgFactStore or embedded Factus receives it.
  @Bean
  @IsReadOnlyEnv
  static BeanPostProcessor readOnlyCryptoKeyStorePostProcessor() {
    return new BeanPostProcessor() {
      @Override
      public Object postProcessAfterInitialization(Object bean, String beanName) {
        return bean instanceof CryptoKeyStore store ? ReadOnlyCryptoKeyStore.wrap(store) : bean;
      }
    };
  }

  // Bind the table setting even when the optional DynamoDB module is absent.
  @ConfigurationProperties(prefix = DynamoTableProperties.PREFIX)
  record DynamoTableProperties(String tableName) {
    static final String PREFIX = "factcast.factus.cryptoshred.cloud.aws.dynamo";
  }

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnMissingBean(CryptoKeyStore.class)
  @EnableConfigurationProperties({KeyDatabaseProperties.class, DynamoTableProperties.class})
  static class Postgres {
    Postgres(DynamoTableProperties dynamo) {
      // Reject a backend mismatch before creating the key pool or running Liquibase.
      Assert.state(
          dynamo.tableName() == null,
          DynamoTableProperties.PREFIX
              + ".tablename is set but no DynamoDB key store is active. Enable"
              + " factcast-factus-shred-keys-dynamo or remove the setting to use PostgreSQL.");
    }

    // A fallback never replaces the fact datasource for plain DataSource injection.
    @Bean
    @Fallback
    @Nullable
    CryptoKeyDataSource shredKeyDataSource(KeyDatabaseProperties properties) {
      if (properties.url() == null) {
        return null;
      }
      return new CryptoKeyDataSource(
          DataSourceBuilder.create()
              .url(properties.url())
              .username(properties.username())
              .password(properties.password())
              .build());
    }

    @Bean(defaultCandidate = false)
    @IsReadAndWriteEnv
    @ConditionalOnBooleanProperty(name = "spring.liquibase.enabled", matchIfMissing = true)
    SpringLiquibase shredKeyLiquibase(DataSource facts, ObjectProvider<CryptoKeyDataSource> keys) {
      var liquibase = new SpringLiquibase();
      DataSource dedicated = keys.getIfAvailable();
      liquibase.setDataSource(dedicated == null ? facts : dedicated);
      liquibase.setChangeLog("classpath:/db/changelog/db.changelog-shred-key.yaml");
      return liquibase;
    }

    @Bean
    @ConditionalOnMissingBean(CryptoKeyGenerator.class)
    JDKCryptoKeyGenerator factcastCryptoKeyGenerator() {
      return new JDKCryptoKeyGenerator();
    }

    @Bean
    @DependsOnDatabaseInitialization
    CryptoKeyStore pgCryptoKeyStore(
        JdbcTemplate jdbc,
        ObjectProvider<CryptoKeyDataSource> keys,
        CryptoKeyGenerator generator,
        ObjectProvider<CryptoMetrics> metrics) {
      var dedicated = keys.getIfAvailable();
      return new PgCryptoKeyStore(
          dedicated == null ? jdbc : new JdbcTemplate(dedicated),
          generator,
          metrics.getIfAvailable(CryptoMetrics.NOP::new));
    }
  }
}
