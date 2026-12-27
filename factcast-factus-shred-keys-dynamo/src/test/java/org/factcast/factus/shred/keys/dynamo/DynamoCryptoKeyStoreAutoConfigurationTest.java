/*
 * Copyright © 2017-2023 factcast.org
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
package org.factcast.factus.shred.keys.dynamo;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Map;
import java.util.UUID;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.shred.keys.CryptoKeyGenerator;
import org.factcast.shred.keys.JDKCryptoKeyGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.util.ClassUtils;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

class DynamoCryptoKeyStoreAutoConfigurationTest {
  @Test
  void usesTheServerTableAndSuppliedClientWithoutAnEngineOrInitializationVector() {
    try (var context = new AnnotationConfigApplicationContext()) {
      configuredTable(context);
      var client = mock(DynamoDbClient.class);
      when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().build());
      context.registerBean(DynamoDbClient.class, () -> client);
      context.register(DynamoCryptoKeyStoreAutoConfiguration.class);
      context.refresh();

      assertThat(
              ClassUtils.isPresent(
                  "org.factcast.factus.shred.CryptoEngine", context.getClassLoader()))
          .isFalse();
      assertThat(context.getBean(CryptoKeyGenerator.class))
          .isInstanceOf(JDKCryptoKeyGenerator.class);
      context
          .getBean(CryptoKeyStore.class)
          .findKeyFor(new CryptoKeyId(UUID.randomUUID(), "AES", 128));
      verify(client)
          .getItem(argThat((GetItemRequest r) -> r.tableName().equals("existing-installation")));
    }
  }

  @Test
  void respectsAnExplicitKeyGenerator() {
    try (var context = new AnnotationConfigApplicationContext()) {
      configuredTable(context);
      var generator = mock(CryptoKeyGenerator.class);
      context.registerBean(CryptoKeyGenerator.class, () -> generator);
      context.registerBean(DynamoDbClient.class, () -> mock(DynamoDbClient.class));
      context.register(DynamoCryptoKeyStoreAutoConfiguration.class);
      context.refresh();

      assertThat(context.getBean(CryptoKeyGenerator.class)).isSameAs(generator);
    }
  }

  @Test
  void refusesToStartWithOnlyTheLegacyClientTableConfigured() {
    try (var context = new AnnotationConfigApplicationContext()) {
      context
          .getEnvironment()
          .getPropertySources()
          .addFirst(
              new MapPropertySource(
                  "legacy-client",
                  Map.of("cryptoshred.cloud.aws.dynamo.tablename", "client-table")));
      context.registerBean(DynamoDbClient.class, () -> mock(DynamoDbClient.class));
      context.register(DynamoCryptoKeyStoreAutoConfiguration.class);
      assertThatThrownBy(context::refresh)
          .hasRootCauseInstanceOf(IllegalArgumentException.class)
          .hasStackTraceContaining("factcast.factus.cryptoshred.cloud.aws.dynamo.tablename");
    }
  }

  @Test
  void respectsAnExplicitStore() {
    try (var context = new AnnotationConfigApplicationContext()) {
      configuredTable(context);
      var store = mock(CryptoKeyStore.class);
      context.registerBean(CryptoKeyStore.class, () -> store);
      context.register(DynamoCryptoKeyStoreAutoConfiguration.class);
      context.refresh();
      assertThat(context.getBean(CryptoKeyStore.class)).isSameAs(store);
    }
  }

  private void configuredTable(AnnotationConfigApplicationContext context) {
    context
        .getEnvironment()
        .getPropertySources()
        .addFirst(
            new MapPropertySource(
                "test",
                Map.of(
                    "factcast.factus.cryptoshred.cloud.aws.dynamo.tablename",
                    "existing-installation")));
  }
}
