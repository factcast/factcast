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
package org.factcast.example.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import org.factcast.core.Fact;
import org.factcast.core.FactCast;
import org.factcast.core.spec.FactSpec;
import org.factcast.core.subscription.SubscriptionRequest;
import org.factcast.core.util.FactCastJson;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
class ExampleClientIntegrationTest {
  static class Database {
    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
      return new PostgreSQLContainer("postgres:15");
    }
  }

  @Test
  @Timeout(90)
  void readsAllPublishedUsersAtVersionThree() {
    // Run the example against an isolated store with the example server's transformations.
    var registry = Path.of("../factcast-example-server/src/main/resources/example-registry");
    try (var context =
        new SpringApplication(ExampleClient.class, Database.class)
            .run(
                "--spring.autoconfigure.exclude=org.factcast.spring.boot.autoconfigure.client.grpc.GrpcFactStoreAutoConfiguration",
                "--factcast.grpc.client.health-check-enabled=false",
                "--factcast.store.schema-registry-url=" + registry.toUri())) {
      var users = new ArrayList<Fact>();
      var request =
          SubscriptionRequest.catchup(FactSpec.ns("users").type("UserCreated").version(3))
              .fromScratch();
      context.getBean(FactCast.class).subscribe(request, users::add).awaitCatchup();

      assertThat(users)
          .extracting(
              fact -> FactCastJson.toObjectNode(fact.jsonPayload()).get("displayName").asText())
          .containsExactly("Horst Lichter", "JW", "Coop");
    }
  }
}
