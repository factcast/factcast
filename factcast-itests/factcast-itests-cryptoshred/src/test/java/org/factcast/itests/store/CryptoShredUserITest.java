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
package org.factcast.itests.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.factcast.shred.keys.CryptoAlgorithm.AES_CBC;
import static org.factcast.shred.keys.CryptoKeySize.BIT_256;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import org.factcast.core.Fact;
import org.factcast.core.FactCast;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.core.util.FactCastJson;
import org.factcast.factus.Factus;
import org.factcast.factus.Handler;
import org.factcast.factus.projection.LocalManagedProjection;
import org.factcast.itests.factus.event.UserRegistered;
import org.factcast.spring.boot.autoconfigure.client.grpc.GrpcFactStoreAutoConfiguration;
import org.factcast.test.IntegrationTest;
import org.factcast.test.PostgresVersion;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest
@Testcontainers
@IntegrationTest
class CryptoShredUserITest {
  @SpringBootApplication(exclude = GrpcFactStoreAutoConfiguration.class)
  static class Application {}

  @Container
  static final PostgreSQLContainer postgres =
      new PostgreSQLContainer("postgres:" + PostgresVersion.get());

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", postgres::getJdbcUrl);
    registry.add("spring.datasource.username", postgres::getUsername);
    registry.add("spring.datasource.password", postgres::getPassword);
  }

  @Autowired Factus factus;
  @Autowired FactCast factCast;
  @Autowired CryptoKeyStore keys;
  @Autowired JdbcTemplate jdbc;

  final UUID userId = UUID.randomUUID();
  final CryptoKeyId keyId = new CryptoKeyId(userId, AES_CBC.getId(), BIT_256.asInt());
  final String userName = "alice";
  final String email = "alice@example.org";

  @Test
  void publishesOnlyTheEmailEncryptedAndReadsItThroughFactus() throws Exception {
    assertThat(keys.findKeyFor(keyId)).isEmpty();
    UUID factId = factus.publish(new UserRegistered(userId, userName, email), Fact::id);
    assertThat(keys.findKeyFor(keyId)).isPresent();

    Fact stored = factCast.fetchById(factId).orElseThrow();
    assertThat(stored.jsonPayload()).doesNotContain(email);
    JsonNode payload = FactCastJson.readTree(stored.jsonPayload());
    assertThat(payload.path("userId").textValue()).isEqualTo(userId.toString());
    assertThat(payload.path("userName").textValue()).isEqualTo(userName);
    JsonNode envelope = payload.path("email");
    assertThat(envelope.path("id").textValue()).isEqualTo(userId.toString());
    assertThat(envelope.path("algo").textValue()).isEqualTo(AES_CBC.getId());
    assertThat(envelope.path("ksize").intValue()).isEqualTo(BIT_256.asInt());
    assertThat(envelope.path("enc").binaryValue()).isNotEmpty();
    assertThat(envelope.path("iv").binaryValue()).hasSize(16);

    UserRegistered replayed = replayUser();
    assertThat(replayed.getUserName()).isEqualTo(userName);
    assertThat(replayed.getEmail().get()).isEqualTo(email);
  }

  @Test
  void replaysTheUserNameAfterTheEmailKeyIsRemoved() throws TimeoutException {
    factus.publish(new UserRegistered(userId, userName, email));
    assertThat(keys.findKeyFor(keyId)).isPresent();
    assertThat(jdbc.update("DELETE FROM shred_key WHERE subject_id = ?", userId)).isOne();

    UserRegistered replayed = replayUser();
    assertThat(replayed.getUserName()).isEqualTo(userName);
    assertThat(replayed.getEmail().isPresent()).isFalse();
    assertThat(keys.findKeyFor(keyId)).isEmpty();
  }

  private UserRegistered replayUser() throws TimeoutException {
    UserDirectory directory = new UserDirectory();
    factus.update(directory, Duration.ofSeconds(30));
    assertThat(directory.users).containsKey(userId);
    return directory.users.get(userId);
  }

  static class UserDirectory extends LocalManagedProjection {
    private final Map<UUID, UserRegistered> users = new HashMap<>();

    @Handler
    void apply(UserRegistered user) {
      users.put(user.getUserId(), user);
    }
  }
}
