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

import static java.util.UUID.randomUUID;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Optional;
import javax.sql.DataSource;
import org.factcast.factus.projection.Aggregate;
import org.factcast.factus.serializer.ProjectionMetaData;
import org.factcast.factus.serializer.SnapshotSerializerId;
import org.factcast.factus.snapshot.SnapshotData;
import org.factcast.factus.snapshot.SnapshotIdentifier;
import org.factcast.test.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Runs a {@link JdbcSnapshotCache} against a real database. Subclasses provide the database
 * (usually a Testcontainer) and the DDL for its dialect.
 */
@Testcontainers
@IntegrationTest
abstract class AbstractJdbcSnapshotCacheIntegrationTest {

  static final String SNAPSHOT_TABLE = "factcast_snapshot";
  static final String SNAPSHOT_ACCESS_TABLE = "factcast_snapshot_last_accessed";

  /** The database to run against. */
  abstract DataSource dataSource();

  /**
   * Creates {@link #SNAPSHOT_TABLE} and {@link #SNAPSHOT_ACCESS_TABLE}. Must tolerate being called
   * more than once.
   */
  abstract void createTables(Statement statement) throws SQLException;

  JdbcSnapshotCache createCache() throws SQLException {
    try (Connection connection = dataSource().getConnection();
        Statement statement = connection.createStatement()) {
      createTables(statement);
    }
    JdbcSnapshotProperties props =
        new JdbcSnapshotProperties()
            .setSnapshotTableName(SNAPSHOT_TABLE)
            .setSnapshotAccessTableName(SNAPSHOT_ACCESS_TABLE);
    return new JdbcSnapshotCache(props, dataSource());
  }

  @Test
  void simpleSnapshotRoundtrip() throws SQLException {
    JdbcSnapshotCache underTest = createCache();
    SnapshotIdentifier id = SnapshotIdentifier.of(TestAggregate.class, randomUUID());

    // initially empty
    assertThat(underTest.find(id)).isEmpty();

    // set and retrieve
    underTest.store(
        id, new SnapshotData("foo".getBytes(), SnapshotSerializerId.of("narf"), randomUUID()));
    Optional<SnapshotData> snapshot = underTest.find(id);
    assertThat(snapshot).isNotEmpty();
    assertThat(snapshot.get().serializedProjection()).isEqualTo("foo".getBytes());

    // overwrite and retrieve
    underTest.store(
        id, new SnapshotData("bar".getBytes(), SnapshotSerializerId.of("narf"), randomUUID()));
    snapshot = underTest.find(id);
    assertThat(snapshot).isNotEmpty();
    assertThat(snapshot.get().serializedProjection()).isEqualTo("bar".getBytes());

    // clear and make sure, it is cleared
    underTest.remove(id);
    assertThat(underTest.find(id)).isEmpty();
  }

  @ProjectionMetaData(revisionId = "1")
  static class TestAggregate extends Aggregate {}
}
