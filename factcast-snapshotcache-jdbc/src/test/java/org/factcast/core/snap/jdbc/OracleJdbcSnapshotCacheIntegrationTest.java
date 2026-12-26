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

import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import lombok.SneakyThrows;
import oracle.jdbc.datasource.impl.OracleDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.oracle.OracleContainer;

class OracleJdbcSnapshotCacheIntegrationTest extends AbstractJdbcSnapshotCacheIntegrationTest {

  @Container
  static final OracleContainer oracle =
      new OracleContainer("gvenzl/oracle-free:23.4-slim-faststart");

  @Override
  @SneakyThrows
  DataSource dataSource() {
    OracleDataSource ds = new OracleDataSource();
    ds.setURL(oracle.getJdbcUrl());
    ds.setUser(oracle.getUsername());
    ds.setPassword(oracle.getPassword());
    return ds;
  }

  @Override
  void createTables(Statement statement) throws SQLException {
    statement.execute(
        """
        CREATE TABLE IF NOT EXISTS factcast_snapshot (
            projection_class VARCHAR2(512) NOT NULL,
            aggregate_id VARCHAR2(36) NULL,
            last_fact_id VARCHAR2(36) NOT NULL,
            bytes BLOB,
            snapshot_serializer_id VARCHAR2(128) NOT NULL,
            CONSTRAINT uq_factcast_snapshot UNIQUE (projection_class, aggregate_id)
        )
        """);
    statement.execute(
        """
        CREATE TABLE IF NOT EXISTS factcast_snapshot_last_accessed (
            projection_class VARCHAR2(512),
            aggregate_id VARCHAR2(36) NULL,
            last_accessed DATE DEFAULT SYSDATE NOT NULL,
            CONSTRAINT uq_factcast_snapshot_last_accessed UNIQUE (projection_class, aggregate_id)
        )
        """);
    statement.execute(
        """
        CREATE INDEX IF NOT EXISTS factcast_snapshot_last_accessed_index
            ON factcast_snapshot_last_accessed (last_accessed)
        """);
  }
}
