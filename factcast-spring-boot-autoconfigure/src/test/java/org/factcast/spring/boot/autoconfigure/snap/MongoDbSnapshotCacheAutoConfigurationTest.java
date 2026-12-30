/*
 * Copyright © 2017-2020 factcast.org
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
package org.factcast.spring.boot.autoconfigure.snap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.mongodb.client.MongoClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.factcast.core.snap.mongo.MongoDbSnapshotCache;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

class MongoDbSnapshotCacheAutoConfigurationTest {

  private static final String CURRENT = "spring.mongodb.database";
  private static final String LEGACY = "spring.data.mongodb.database";

  @Test
  void usesDefaultDatabase() {
    assertThat(databaseNameWith(Map.of())).isEqualTo("factcast");
  }

  @Test
  void usesCurrentProperty() {
    assertThat(databaseNameWith(Map.of(CURRENT, "current"))).isEqualTo("current");
  }

  @Test
  void fallsBackToLegacyProperty() {
    assertThat(databaseNameWith(Map.of(LEGACY, "legacy"))).isEqualTo("legacy");
  }

  @Test
  void prefersCurrentProperty() {
    assertThat(databaseNameWith(Map.of(CURRENT, "current", LEGACY, "legacy"))).isEqualTo("current");
  }

  private static String databaseNameWith(Map<String, Object> properties) {
    List<Object> databaseNames = new ArrayList<>();
    try (var ignored =
            mockConstruction(
                MongoDbSnapshotCache.class,
                (mock, context) -> databaseNames.add(context.arguments().get(1)));
        var ctx = new AnnotationConfigApplicationContext()) {
      ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", properties));
      ctx.registerBean(MongoClient.class, () -> mock(MongoClient.class));
      ctx.register(MongoDbSnapshotCacheAutoConfiguration.class);
      ctx.refresh();
    }
    assertThat(databaseNames).hasSize(1);
    return (String) databaseNames.get(0);
  }
}
