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
package org.factcast.example.client.mongodb.hello;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.factcast.core.FactStreamPosition;
import org.factcast.core.util.FactCastJson;
import org.factcast.example.client.mongodb.hello.events.UserChangedV1;
import org.factcast.example.client.mongodb.hello.events.UserCreatedV1;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;

@Tag("integration")
@Testcontainers
class MongoProjectionIntegrationTest {
  @Container
  static final MongoDBContainer mongo = new MongoDBContainer("mongo:7.0").withReplicaSet();

  private final Config config = new Config();
  private final UUID id = UUID.randomUUID();
  private final UserCreatedV1 created =
      FactCastJson.readValue(
          UserCreatedV1.class,
          """
          {"aggregateId":"%s","firstName":"Lena","lastName":"Lichter"}
          """
              .formatted(id));
  private final UserChangedV1 changed =
      FactCastJson.readValue(
          UserChangedV1.class,
          """
          {"aggregateId":"%s","firstName":"Lena","lastName":"Lauch"}
          """
              .formatted(id));

  @Test
  void keepsManagedAndSubscribedProjectionStateSeparate() {
    try (var client =
        config.mongoDbClient(mongo.getHost(), mongo.getFirstMappedPort().toString())) {
      var database = config.mongoDatabase(client);
      var managed = new UserMongoDbManagedProjection(database);
      var subscribed = new UserMongoDbSubscribedProjection(database);
      managed.apply(created);
      subscribed.apply(created);

      subscribed.apply(changed);
      var position = FactStreamPosition.of(UUID.randomUUID(), 2);
      subscribed.factStreamPosition(position);

      var resumed = new UserMongoDbSubscribedProjection(database);
      assertThat(resumed.findByFirstName("Lena").getLastName()).isEqualTo("Lauch");
      assertThat(resumed.factStreamPosition()).isEqualTo(position);
      assertThat(managed.findByFirstName("Lena").getLastName()).isEqualTo("Lichter");
      assertThat(managed.factStreamPosition()).isNull();
    }
  }

  @Test
  void rollsBackTheNameAndPositionTogether() {
    try (var client =
        config.mongoDbClient(mongo.getHost(), mongo.getFirstMappedPort().toString())) {
      var factory = config.mongoDbFactory(client);
      var projection =
          new UserMongoDbTxManagedProjection(
              config.mongoTransactionManager(factory), config.mongoTemplate(factory));
      var initial = FactStreamPosition.of(UUID.randomUUID(), 1);
      projection.begin();
      projection.apply(created);
      projection.transactionalFactStreamPosition(initial);
      projection.commit();

      projection.begin();
      projection.apply(changed);
      projection.transactionalFactStreamPosition(FactStreamPosition.of(UUID.randomUUID(), 2));
      assertThat(projection.findByAggregateId(id).getLastName()).isEqualTo("Lauch");
      projection.rollback();

      assertThat(projection.findByAggregateId(id).getLastName()).isEqualTo("Lichter");
      assertThat(projection.factStreamPosition()).isEqualTo(initial);
    }
  }
}
