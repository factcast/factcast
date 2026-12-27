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

import org.factcast.store.StoreConfigurationProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.Assert;

@ConfigurationProperties(prefix = KeyDatabaseProperties.PREFIX, ignoreUnknownFields = false)
record KeyDatabaseProperties(String url, String username, String password) {
  static final String PREFIX = StoreConfigurationProperties.PROPERTIES_PREFIX + ".key-database";

  KeyDatabaseProperties {
    // Incomplete settings must not silently put keys in the fact database.
    if (url != null || username != null || password != null) {
      Assert.isTrue(
          url != null && url.startsWith("jdbc:postgresql:"),
          PREFIX + ".url must be a PostgreSQL JDBC URL");
    }
  }

  @Override
  public String toString() {
    // The JDBC URL may contain credentials as well.
    return "KeyDatabaseProperties[dedicated=" + (url != null) + "]";
  }
}
