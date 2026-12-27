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
package org.factcast.server.grpc;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.store.StoreConfigurationProperties;
import org.factcast.store.internal.PgCryptoKeyStoreAutoConfiguration;
import org.factcast.test.IntegrationTest;
import org.factcast.test.PostgresVersion;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.liquibase.autoconfigure.LiquibaseAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@IntegrationTest
@Testcontainers(disabledWithoutDocker = true)
@Import(StoreConfigurationProperties.class)
@ImportAutoConfiguration({
  DataSourceAutoConfiguration.class,
  JdbcTemplateAutoConfiguration.class,
  LiquibaseAutoConfiguration.class,
  PgCryptoKeyStoreAutoConfiguration.class
})
class PgCryptoKeyGrpcITest extends AbstractCryptoKeyGrpcTest {
  @Container
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer("postgres:" + PostgresVersion.get());

  @Container
  static final PostgreSQLContainer keys =
      new PostgreSQLContainer("postgres:" + PostgresVersion.get())
          .withDatabaseName("keys")
          .withUsername("key_owner")
          .withPassword("key_database_test_password");

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", postgres::getJdbcUrl);
    registry.add("spring.datasource.username", postgres::getUsername);
    registry.add("spring.datasource.password", postgres::getPassword);
    registry.add("factcast.store.key-database.url", keys::getJdbcUrl);
    registry.add("factcast.store.key-database.username", keys::getUsername);
    registry.add("factcast.store.key-database.password", keys::getPassword);
  }

  @Autowired CryptoKeyStore backend;
  @Autowired JdbcTemplate jdbc;

  @Test
  void clientsUseOnlyTheDedicatedDatabaseForKeys() {
    var keyJdbc =
        new JdbcTemplate(
            new DriverManagerDataSource(keys.getJdbcUrl(), keys.getUsername(), keys.getPassword()));
    assertThat(tableExists(jdbc, "fact")).isTrue();
    assertThat(tableExists(jdbc, "shred_key")).isFalse();
    assertThat(tableExists(keyJdbc, "fact")).isFalse();
    assertThat(tableExists(keyJdbc, "shred_key")).isTrue();

    UUID subject = UUID.randomUUID();
    var keyId = new CryptoKeyId(subject, "AES", 256);
    var otherSize = new CryptoKeyId(subject, "AES", 128);
    var reader = client("events", "test-only");
    var publisher = client("publisher", "test-only");
    assertThat(reader.findKeyFor(keyId)).isEmpty();
    assertThat(backend.findKeyFor(keyId)).isEmpty();
    byte[] created = publisher.getOrCreateKeyFor(keyId);
    assertThat(created).hasSize(32);
    assertThat(backend.findKeyFor(keyId).orElseThrow()).containsExactly(created);
    assertThat(reader.findKeyFor(keyId).orElseThrow()).containsExactly(created);
    assertThat(publisher.getOrCreateKeyFor(keyId)).containsExactly(created);
    byte[] existing = backend.getOrCreateKeyFor(otherSize);
    assertThat(publisher.getOrCreateKeyFor(otherSize)).containsExactly(existing);
    assertThat(keyJdbc.update("DELETE FROM shred_key WHERE subject_id = ?", subject)).isEqualTo(2);
    assertThat(reader.findKeyFor(keyId)).isEmpty();
  }

  private boolean tableExists(JdbcTemplate db, String table) {
    return Boolean.TRUE.equals(
        db.queryForObject("SELECT to_regclass(?) IS NOT NULL", Boolean.class, table));
  }
}
