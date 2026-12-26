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
package org.factcast.core.snap.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.*;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.awaitility.Awaitility;
import org.factcast.factus.serializer.SnapshotSerializerId;
import org.factcast.factus.snapshot.SnapshotData;
import org.factcast.factus.snapshot.SnapshotIdentifier;
import org.factcast.test.PostgresVersion;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.postgresql.PostgreSQLContainer;

class PostgresJdbcSnapshotCacheIntegrationTest extends AbstractJdbcSnapshotCacheIntegrationTest {

  @Container
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer("postgres:" + PostgresVersion.get());

  @Override
  DataSource dataSource() {
    PGSimpleDataSource ds = new PGSimpleDataSource();
    ds.setURL(postgres.getJdbcUrl());
    ds.setUser(postgres.getUsername());
    ds.setPassword(postgres.getPassword());
    return ds;
  }

  @Override
  void createTables(Statement statement) throws SQLException {
    statement.execute(
        """
        CREATE TABLE IF NOT EXISTS factcast_snapshot(projection_class VARCHAR(512), aggregate_id VARCHAR(36) NULL, last_fact_id VARCHAR(36),
            bytes BYTEA, snapshot_serializer_id VARCHAR(128), PRIMARY KEY (projection_class, aggregate_id));
        CREATE TABLE IF NOT EXISTS factcast_snapshot_last_accessed(projection_class VARCHAR(512), aggregate_id VARCHAR(36) NULL,
            last_accessed DATE NOT NULL DEFAULT CURRENT_DATE, PRIMARY KEY (projection_class, aggregate_id));
        CREATE INDEX IF NOT EXISTS factcast_snapshot_last_accessed_index ON factcast_snapshot_last_accessed(last_accessed);
        """);
  }

  @Test
  void removesStaleSnapshotsOnStart() throws SQLException {
    // separate tables, so that the round trip test does not interfere
    try (Connection c = dataSource().getConnection();
        Statement s = c.createStatement()) {
      s.execute(
          """
          CREATE TABLE IF NOT EXISTS cleanup_snapshot(projection_class VARCHAR(512), aggregate_id VARCHAR(36) NULL, last_fact_id VARCHAR(36),
              bytes BYTEA, snapshot_serializer_id VARCHAR(128), PRIMARY KEY (projection_class, aggregate_id));
          CREATE TABLE IF NOT EXISTS cleanup_snapshot_access(projection_class VARCHAR(512), aggregate_id VARCHAR(36) NULL,
              last_accessed DATE NOT NULL DEFAULT CURRENT_DATE, PRIMARY KEY (projection_class, aggregate_id));
          """);
    }
    JdbcSnapshotProperties properties =
        new JdbcSnapshotProperties()
            .setSnapshotTableName("cleanup_snapshot")
            .setSnapshotAccessTableName("cleanup_snapshot_access");
    int staleDays = properties.getDeleteSnapshotStaleForDays();

    SnapshotIdentifier stale1 = SnapshotIdentifier.of(TestAggregate.class, UUID.randomUUID());
    SnapshotIdentifier fresh = SnapshotIdentifier.of(TestAggregate.class, UUID.randomUUID());
    SnapshotIdentifier stale2 = SnapshotIdentifier.of(TestAggregate.class, UUID.randomUUID());
    insertSnapshot(stale1, LocalDate.now().minusDays(staleDays + 5));
    insertSnapshot(fresh, LocalDate.now().minusDays(staleDays - 1));
    insertSnapshot(stale2, LocalDate.now().minusDays(staleDays + 1));
    assertThat(aggregateIds()).hasSize(3);

    // creating the cache triggers the cleanup
    new JdbcSnapshotCache(properties, dataSource());

    Awaitility.await().until(() -> aggregateIds().size() == 1);
    assertThat(aggregateIds()).containsExactly(fresh.aggregateId().toString());
  }

  private List<String> aggregateIds() throws SQLException {
    try (Connection c = dataSource().getConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery("SELECT aggregate_id FROM cleanup_snapshot")) {
      List<String> ids = new ArrayList<>();
      while (rs.next()) {
        ids.add(rs.getString(1));
      }
      return ids;
    }
  }

  private void insertSnapshot(SnapshotIdentifier id, LocalDate lastAccessed) throws SQLException {
    SnapshotData snapshot =
        new SnapshotData(
            new byte[] {1, 2, 3}, SnapshotSerializerId.of("serializer"), UUID.randomUUID());
    try (Connection c = dataSource().getConnection();
        PreparedStatement snap =
            c.prepareStatement("INSERT INTO cleanup_snapshot VALUES (?, ?, ?, ?, ?)");
        PreparedStatement access =
            c.prepareStatement("INSERT INTO cleanup_snapshot_access VALUES (?, ?, ?)")) {
      snap.setString(1, id.projectionClass().getName());
      snap.setString(2, id.aggregateId().toString());
      snap.setString(3, snapshot.lastFactId().toString());
      snap.setBytes(4, snapshot.serializedProjection());
      snap.setString(5, snapshot.snapshotSerializerId().name());
      snap.executeUpdate();

      access.setString(1, id.projectionClass().getName());
      access.setString(2, id.aggregateId().toString());
      access.setTimestamp(3, Timestamp.valueOf(lastAccessed.atStartOfDay()));
      access.executeUpdate();
    }
  }
}
