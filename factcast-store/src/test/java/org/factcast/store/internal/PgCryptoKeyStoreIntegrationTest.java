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

import static org.assertj.core.api.Assertions.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.*;
import org.factcast.core.store.CorruptCryptoKeyException;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.core.store.FactStore;
import org.factcast.core.store.ReadOnlyKeyStoreException;
import org.factcast.shred.keys.CryptoKey;
import org.factcast.shred.keys.CryptoKeyGenerator;
import org.factcast.shred.metrics.CryptoMetrics;
import org.factcast.test.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.Transactional;

@SpringJUnitConfig(PgTestConfiguration.class)
@Sql(statements = "TRUNCATE TABLE shred_key")
@IntegrationTest
class PgCryptoKeyStoreIntegrationTest {
  @Autowired FactStore store;
  @Autowired JdbcTemplate jdbc;
  @Autowired CryptoKeyGenerator generator;
  private final UUID owner = UUID.randomUUID();
  private final CryptoKeyId keyId = new CryptoKeyId(owner, "AES", 256);

  @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
  static class Server {}

  @Test
  void recordsKeyMetricsWithoutTheClientStarter() {
    new ApplicationContextRunner()
        .withUserConfiguration(Server.class)
        .withConfiguration(AutoConfigurations.of(PgCryptoKeyStoreAutoConfiguration.class))
        .withPropertyValues("spring.liquibase.enabled=false")
        .withBean(JdbcTemplate.class, () -> jdbc)
        .withBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new)
        .run(
            context -> {
              var keys = context.getBean(CryptoKeyStore.class);
              var registry = context.getBean(SimpleMeterRegistry.class);
              byte[] created = keys.getOrCreateKeyFor(keyId);
              assertThat(keys.findKeyFor(keyId)).hasValue(created);

              assertThat(registry.get("cryptoshred.key.lookup").counter().count()).isEqualTo(2);
              assertThat(registry.get("cryptoshred.key.creation").counter().count()).isOne();
              assertThat(registry.get("cryptoshred_find_key").timer().count()).isEqualTo(2);
              assertThat(registry.get("cryptoshred_create_key").timer().count()).isOne();
            });
  }

  @ParameterizedTest
  @NullSource
  @EmptySource
  @Transactional
  void malformedStoredKeyIsNeverTreatedAsMissing(byte[] corrupt) {
    // Shadow the constrained table for this transaction to simulate a damaged external schema.
    jdbc.execute(
        "CREATE TEMP TABLE shred_key ON COMMIT DROP AS SELECT * FROM shred_key WITH NO DATA");
    jdbc.update(
        "INSERT INTO shred_key (subject_id, algorithm, key_size_bits, key_bytes) VALUES (?, ?, ?, ?)",
        owner,
        keyId.algorithm(),
        keyId.keySizeBits(),
        corrupt);

    assertThatThrownBy(() -> store.findKeyFor(keyId)).isInstanceOf(CorruptCryptoKeyException.class);
    assertThatThrownBy(() -> store.getOrCreateKeyFor(keyId))
        .isInstanceOf(CorruptCryptoKeyException.class);
    assertThat(jdbc.queryForObject("SELECT key_bytes FROM shred_key", byte[].class))
        .isEqualTo(corrupt);
  }

  @Test
  void rejectsAnEmptyGeneratedKeyBeforeInsert() {
    var writer =
        new PgCryptoKeyStore(
            jdbc, (algorithm, size) -> CryptoKey.fromBytes(new byte[0]), new CryptoMetrics.NOP());

    assertThatThrownBy(() -> writer.getOrCreateKeyFor(keyId))
        .isInstanceOf(CorruptCryptoKeyException.class);
    assertThat(store.findKeyFor(keyId)).isEmpty();
  }

  @Test
  void databaseEnforcesSelectorLimitsForDirectWrites() {
    assertThat(insertKey("Z", 1)).isOne();
    assertThat(insertKey("aB" + "9".repeat(62), 65536)).isOne();

    for (String algorithm :
        new String[] {"", "1AES", "AES-CBC", "A B", "ÄES", "AES\n", "A".repeat(65)}) {
      assertCheckViolation(algorithm, 256);
    }
    assertCheckViolation("AES", 0);
    assertCheckViolation("AES", 65537);
  }

  private void assertCheckViolation(String algorithm, int size) {
    assertThatThrownBy(() -> insertKey(algorithm, size))
        .as("algorithm <%s>, key size %s", algorithm, size)
        .isInstanceOf(DataIntegrityViolationException.class)
        .rootCause()
        .isInstanceOfSatisfying(
            SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("23514"));
  }

  private int insertKey(String algorithm, int size) {
    return jdbc.update(
        "INSERT INTO shred_key (subject_id, algorithm, key_size_bits, key_bytes) VALUES (?, ?, ?, ?)",
        owner,
        algorithm,
        size,
        new byte[32]);
  }

  @Test
  void persistsBySubjectAlgorithmAndSizeAndObservesDeletion() {
    var otherSize = new CryptoKeyId(owner, "AES", 128);
    assertThat(store.findKeyFor(keyId)).isEmpty();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM shred_key", Integer.class)).isZero();
    byte[] original = store.getOrCreateKeyFor(keyId);
    assertThat(original).hasSize(32);
    assertThat(store.findKeyFor(otherSize)).isEmpty();
    assertThat(store.findKeyFor(new CryptoKeyId(owner, "Other", 256))).isEmpty();
    assertThat(store.findKeyFor(new CryptoKeyId(UUID.randomUUID(), "AES", 256))).isEmpty();
    assertThat(store.getOrCreateKeyFor(otherSize)).hasSize(16);

    assertThat(jdbc.update("DELETE FROM shred_key WHERE subject_id = ?", owner)).isEqualTo(2);
    assertThat(store.findKeyFor(keyId)).isEmpty();
    assertThat(store.findKeyFor(otherSize)).isEmpty();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM shred_key", Integer.class)).isZero();
  }

  @Test
  void readOnlyStoreCanReuseButCannotRecreateADeletedKey() {
    byte[] existing = store.getOrCreateKeyFor(keyId);
    new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(PgCryptoKeyStoreAutoConfiguration.class))
        .withPropertyValues("factcast.store.read-only-mode-enabled=true")
        .withBean(JdbcTemplate.class, () -> jdbc)
        .run(
            context -> {
              var reader = context.getBean(CryptoKeyStore.class);
              assertThat(reader.findKeyFor(keyId)).hasValue(existing);
              assertThat(reader.getOrCreateKeyFor(keyId)).containsExactly(existing);

              jdbc.update("DELETE FROM shred_key WHERE subject_id = ?", owner);
              assertThat(reader.findKeyFor(keyId)).isEmpty();
              assertThatThrownBy(() -> reader.getOrCreateKeyFor(keyId))
                  .isInstanceOf(ReadOnlyKeyStoreException.class)
                  .hasMessageContaining("read-only");
              assertThat(store.findKeyFor(keyId)).isEmpty();
            });
  }

  @Test
  void concurrentCreatorsReceiveTheSamePersistedKey() throws Exception {
    // Hold each writer after its initial miss, so both try to insert a different candidate.
    var ready = new CyclicBarrier(2);
    CryptoKeyGenerator racingGenerator =
        (algorithm, size) -> {
          var key = generator.generateKey(algorithm, size);
          try {
            ready.await(10, TimeUnit.SECONDS);
          } catch (Exception e) {
            throw new AssertionError(e);
          }
          return key;
        };
    var writer = new PgCryptoKeyStore(jdbc, racingGenerator, new CryptoMetrics.NOP());
    var pool = Executors.newFixedThreadPool(2);
    try {
      var first = pool.submit(() -> writer.getOrCreateKeyFor(keyId));
      var second = pool.submit(() -> writer.getOrCreateKeyFor(keyId));
      byte[] winner = first.get(20, TimeUnit.SECONDS);
      assertThat(second.get(20, TimeUnit.SECONDS)).containsExactly(winner);
      assertThat(store.getOrCreateKeyFor(keyId)).containsExactly(winner);
      assertThat(jdbc.queryForObject("SELECT count(*) FROM shred_key", Integer.class)).isOne();
    } finally {
      pool.shutdownNow();
    }
  }
}
