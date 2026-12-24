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
package org.factcast.server.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.stream.Stream;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.factus.shred.CryptoEngine;
import org.factcast.factus.shred.JDKCryptoEngine;
import org.factcast.factus.shred.keys.dynamo.DynamoCryptoKeyStoreAutoConfiguration;
import org.factcast.factus.shred.spring.boot.autoconfiguration.CryptoShredAutoConfiguration;
import org.factcast.shred.keys.CryptoKeyGenerator;
import org.factcast.shred.keys.JDKCryptoKeyGenerator;
import org.factcast.store.internal.PgCryptoKeyStoreAutoConfiguration;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

class CryptoKeyGeneratorConfigurationTest {
  static Stream<Named<ApplicationContextRunner>> backends() {
    var application =
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CryptoShredAutoConfiguration.class))
            .withPropertyValues("factcast.factus.cryptoshred.useRandomInitVector=true");
    return Stream.of(
        Named.of(
            "PostgreSQL",
            application
                .withConfiguration(AutoConfigurations.of(PgCryptoKeyStoreAutoConfiguration.class))
                .withPropertyValues("spring.liquibase.enabled=false")
                .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))),
        Named.of(
            "DynamoDB",
            application
                .withConfiguration(
                    AutoConfigurations.of(DynamoCryptoKeyStoreAutoConfiguration.class))
                .withPropertyValues("factcast.factus.cryptoshred.cloud.aws.dynamo.tablename=keys")
                .withBean(DynamoDbClient.class, () -> mock(DynamoDbClient.class))));
  }

  @ParameterizedTest
  @MethodSource("backends")
  void customEngineLeavesTheDefaultGeneratorInPlace(ApplicationContextRunner application) {
    var engine = mock(CryptoEngine.class);
    application
        .withBean(CryptoEngine.class, () -> engine)
        .run(
            context -> {
              assertThat(context).hasSingleBean(CryptoKeyStore.class);
              assertThat(context.getBean(CryptoEngine.class)).isSameAs(engine);
              assertThat(context.getBean(CryptoKeyGenerator.class))
                  .isInstanceOf(JDKCryptoKeyGenerator.class);
            });
  }

  @ParameterizedTest
  @MethodSource("backends")
  void customGeneratorLeavesTheDefaultEngineInPlace(ApplicationContextRunner application) {
    var generator = mock(CryptoKeyGenerator.class);
    application
        .withBean(CryptoKeyGenerator.class, () -> generator)
        .run(
            context -> {
              assertThat(context)
                  .hasSingleBean(CryptoKeyStore.class)
                  .hasSingleBean(CryptoKeyGenerator.class);
              assertThat(context.getBean(CryptoKeyGenerator.class)).isSameAs(generator);
              assertThat(context.getBean(CryptoEngine.class)).isInstanceOf(JDKCryptoEngine.class);
            });
  }

  @ParameterizedTest
  @MethodSource("backends")
  void acceptsIndependentEngineAndGenerator(ApplicationContextRunner application) {
    var engine = mock(CryptoEngine.class);
    var generator = mock(CryptoKeyGenerator.class);
    application
        .withBean(CryptoEngine.class, () -> engine)
        .withBean(CryptoKeyGenerator.class, () -> generator)
        .run(
            context -> {
              assertThat(context).hasSingleBean(CryptoKeyStore.class);
              assertThat(context.getBean(CryptoEngine.class)).isSameAs(engine);
              assertThat(context.getBean(CryptoKeyGenerator.class)).isSameAs(generator);
            });
  }
}
