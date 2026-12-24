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
package org.factcast.factus.shred.keys.dynamo;

import org.factcast.core.store.CryptoKeyStore;
import org.factcast.shred.keys.CryptoKeyGenerator;
import org.factcast.shred.keys.JDKCryptoKeyGenerator;
import org.factcast.shred.metrics.CryptoMetrics;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

@AutoConfiguration(
    beforeName =
        "org.factcast.factus.shred.spring.boot.autoconfiguration.CryptoShredAutoConfiguration")
@ConditionalOnMissingBean(CryptoKeyStore.class)
@EnableConfigurationProperties(DynamoCryptoKeyStoreProperties.class)
public class DynamoCryptoKeyStoreAutoConfiguration {
  @Bean
  @ConditionalOnMissingBean(CryptoKeyGenerator.class)
  public JDKCryptoKeyGenerator factcastCryptoKeyGenerator() {
    return new JDKCryptoKeyGenerator();
  }

  @Bean
  public DynamoDBCryptoKeyStore dynamoCryptoKeyStore(
      CryptoKeyGenerator keyGenerator,
      DynamoDbClient client,
      ObjectProvider<CryptoMetrics> metrics,
      DynamoCryptoKeyStoreProperties properties) {
    return new DynamoDBCryptoKeyStore(
        keyGenerator,
        client,
        metrics.getIfAvailable(CryptoMetrics.NOP::new),
        properties.tableName());
  }
}
