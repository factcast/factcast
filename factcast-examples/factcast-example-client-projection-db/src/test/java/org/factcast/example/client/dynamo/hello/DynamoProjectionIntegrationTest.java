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
package org.factcast.example.client.dynamo.hello;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.UUID;
import org.factcast.core.FactStreamPosition;
import org.factcast.core.util.FactCastJson;
import org.factcast.example.client.dynamo.hello.events.UserChangedV1;
import org.factcast.example.client.dynamo.hello.events.UserCreatedV1;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.enhanced.dynamodb.Key;
import software.amazon.awssdk.enhanced.dynamodb.TableSchema;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

@Tag("integration")
@Testcontainers
class DynamoProjectionIntegrationTest {
  @Container
  static final GenericContainer<?> dynamo =
      new GenericContainer<>("amazon/dynamodb-local:2.2.1").withExposedPorts(8000);

  @Test
  void persistsNameChangesAndResumesAtTheSavedPosition() {
    try (var client =
        DynamoDbClient.builder()
            .endpointOverride(
                URI.create("http://" + dynamo.getHost() + ":" + dynamo.getFirstMappedPort()))
            .region(Region.EU_CENTRAL_1)
            .credentialsProvider(
                StaticCredentialsProvider.create(AwsBasicCredentials.create("local", "local")))
            .build()) {
      var tables = new Config().dynamoDbEnhancedClient(client);
      var users = tables.table("users", TableSchema.fromImmutableClass(UserSchema.class));
      var projection = new DynamoProjection(client, "stateTable");
      var key = Key.builder().partitionValue("Lena").build();
      projection.apply(
          FactCastJson.readValue(
              UserCreatedV1.class,
              """
              {"firstName":"Lena","lastName":"Lichter"}
              """));
      assertThat(users.getItem(key).lastName()).isEqualTo("Lichter");

      projection.apply(
          FactCastJson.readValue(
              UserChangedV1.class,
              """
              {"firstName":"Lena","lastName":"Lauch"}
              """));
      var position = FactStreamPosition.of(UUID.randomUUID(), 2);
      projection.factStreamPosition(position);

      assertThat(users.getItem(key).lastName()).isEqualTo("Lauch");
      assertThat(new DynamoProjection(client, "stateTable").factStreamPosition())
          .isEqualTo(position);
    }
  }
}
