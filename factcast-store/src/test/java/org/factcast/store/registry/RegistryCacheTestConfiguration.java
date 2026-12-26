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
package org.factcast.store.registry;

import java.sql.*;
import java.util.UUID;
import java.util.regex.*;
import lombok.extern.slf4j.Slf4j;
import org.factcast.core.FactCast;
import org.factcast.core.store.FactStore;
import org.factcast.store.internal.PgTestConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.*;

/**
 * For tests that change the schema and transformation store tables directly and expect the caches
 * to be invalidated via Postgres notifications.
 *
 * <p>All factcast-store integration tests share one Postgres instance. These tests modify registry
 * rows and assert on the complete registry content, so every Spring context gets a freshly created
 * database (migrated by Liquibase on start-up). Combined with {@code @DirtiesContext}, each test
 * class starts from a clean state without interfering with other tests.
 */
@Configuration
@Import(PgTestConfiguration.class)
@Slf4j
public class RegistryCacheTestConfiguration {

  public static final String REGISTRY_PROPERTIES =
      """
      factcast.store.schema-registry-url=classpath:cache-test-registry
      factcast.store.allow-unvalidated-publish=false
      factcast.store.persistent-registry=true
      factcast.store.persistent-transformation-cache=true
      """;

  private static final Pattern PG_URL =
      Pattern.compile("^(jdbc:postgresql://[^/]+/)([^?]*)(.*)$");

  @Bean
  @Primary
  public org.apache.tomcat.jdbc.pool.DataSource freshDatabase(DataSourceProperties props)
      throws SQLException {
    Matcher m = PG_URL.matcher(props.getUrl());
    if (!m.matches()) {
      throw new IllegalStateException("Unexpected datasource url: " + props.getUrl());
    }
    String db = "registrycache_" + UUID.randomUUID().toString().replace("-", "");
    try (Connection c =
            DriverManager.getConnection(props.getUrl(), props.getUsername(), props.getPassword());
        Statement s = c.createStatement()) {
      s.execute("CREATE DATABASE " + db);
    }
    log.info("Created database {} for registry cache tests", db);
    return props
        .initializeDataSourceBuilder()
        .type(org.apache.tomcat.jdbc.pool.DataSource.class)
        .url(m.group(1) + db + m.group(3))
        .build();
  }

  @Bean
  public FactCast factCast(FactStore store) {
    return FactCast.from(store);
  }
}
