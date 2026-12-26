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

import com.mysql.cj.jdbc.MysqlDataSource;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.mysql.MySQLContainer;

class MySqlJdbcSnapshotCacheIntegrationTest extends AbstractJdbcSnapshotCacheIntegrationTest {

  @Container static final MySQLContainer mysql = new MySQLContainer("mysql:8.4");

  @Override
  DataSource dataSource() {
    MysqlDataSource ds = new MysqlDataSource();
    ds.setURL(mysql.getJdbcUrl());
    ds.setUser(mysql.getUsername());
    ds.setPassword(mysql.getPassword());
    return ds;
  }

  @Override
  void createTables(Statement statement) throws SQLException {
    statement.execute(
        """
        CREATE TABLE IF NOT EXISTS factcast_snapshot (
            projection_class VARCHAR(512) NOT NULL,
            aggregate_id VARCHAR(36) NULL,
            last_fact_id VARCHAR(36) NOT NULL,
            bytes BLOB,
            snapshot_serializer_id VARCHAR(128) NOT NULL,
            UNIQUE KEY (projection_class, aggregate_id)
        )
        """);
    statement.execute(
        """
        CREATE TABLE IF NOT EXISTS factcast_snapshot_last_accessed (
            projection_class VARCHAR(512) NOT NULL,
            aggregate_id VARCHAR(36) NULL,
            last_accessed DATE NOT NULL DEFAULT (CURRENT_DATE),
            UNIQUE KEY (projection_class, aggregate_id),
            INDEX factcast_snapshot_last_accessed_index (last_accessed)
        )
        """);
  }
}
