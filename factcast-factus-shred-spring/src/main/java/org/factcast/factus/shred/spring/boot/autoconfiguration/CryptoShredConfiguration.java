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
package org.factcast.factus.shred.spring.boot.autoconfiguration;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.NonNull;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.core.util.FactCastJson;
import org.factcast.factus.event.DefaultEventSerializer;
import org.factcast.factus.event.EventSerializer;
import org.factcast.factus.shred.*;
import org.factcast.shred.metrics.CryptoMetrics;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({CryptoShredProperties.class, CryptoShredProperties.Legacy.class})
public class CryptoShredConfiguration {

  @Bean("factcastCryptoKeyRepository")
  @ConditionalOnMissingBean(CryptoKeyRepository.class)
  public CryptoKeyRepository cryptoKeyRepository(
      CryptoShredProperties properties,
      ObjectProvider<CryptoKeyStore> local,
      ObjectProvider<GrpcCryptoKeyRepositoryAutoConfiguration.GrpcRepositoryFactory> remote) {
    if (properties.grpc().enabled()) {
      return remote.getObject().create();
    }
    return new FactStoreCryptoKeyRepository(local.getObject());
  }

  @Bean("factcastCryptoModule")
  @ConditionalOnMissingBean
  public CryptoModule cryptoModule(
      @NonNull CryptoKeyRepository repository,
      @NonNull CryptoEngine engine,
      @Autowired(required = false) CryptoMetrics metrics) {
    if (metrics == null) {
      metrics = new CryptoMetrics.NOP();
    }
    return new CryptoModule(engine, repository, metrics);
  }

  @Bean("factcastCryptoEngine")
  @ConditionalOnMissingBean
  public CryptoEngine cryptoEngine(
      CryptoShredProperties properties, CryptoShredProperties.Legacy legacy) {
    String legacyInitVector = properties.legacyInitVector();
    if (legacyInitVector == null) {
      legacyInitVector = legacy.initVector();
    }
    boolean useRandomInitVector =
        properties.useRandomInitVector() != null
            ? properties.useRandomInitVector()
            : legacy.useRandomInitVector();
    if (!useRandomInitVector && (legacyInitVector == null || legacyInitVector.isEmpty())) {
      throw new CryptoPropertyMissingException(
          "Fixed-IV mode requires factcast.factus.cryptoshred.legacyInitVector or cryptoshred.initVector.");
    }
    // Random mode uses the configured IV only to read historical payloads without a stored IV.
    return new JDKCryptoEngine(legacyInitVector, useRandomInitVector);
  }

  @Bean
  @ConditionalOnMissingBean
  public ObjectMapper objectMapper(CryptoModule cm) {
    return FactCastJson.mapper().copy().registerModule(cm);
  }

  @Bean
  @ConditionalOnMissingBean(EventSerializer.class)
  public EventSerializer eventSerializer(ObjectMapper mapper, CryptoModule module) {
    // Preserve application customizations without enabling CryptoShred on unrelated JSON endpoints.
    return new DefaultEventSerializer(mapper.copy().registerModule(module));
  }

  public static class CryptoPropertyMissingException extends IllegalArgumentException {

    public CryptoPropertyMissingException(@NonNull String string) {
      super(string);
    }

    private static final long serialVersionUID = 1L;
  }
}
