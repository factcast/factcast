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
package org.factcast.factus.shred.spring.boot.autoconfiguration;

import org.factcast.client.grpc.GrpcFactStore;
import org.factcast.core.store.FactStore;
import org.factcast.factus.shred.CryptoKeyRepository;
import org.factcast.factus.shred.FactStoreCryptoKeyRepository;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

@AutoConfiguration(
    before = CryptoShredAutoConfiguration.class,
    afterName = "org.factcast.spring.boot.autoconfigure.client.grpc.GrpcFactStoreAutoConfiguration")
@ConditionalOnClass(GrpcFactStore.class)
public class GrpcCryptoKeyRepositoryAutoConfiguration {

  @Bean
  @ConditionalOnMissingBean(CryptoKeyRepository.class)
  GrpcRepositoryFactory grpcRepositoryFactory(ObjectProvider<FactStore> stores) {
    return new GrpcRepositoryFactory(stores);
  }

  // Resolve the optional client only when remote key access is enabled.
  record GrpcRepositoryFactory(ObjectProvider<FactStore> stores) {
    CryptoKeyRepository create() {
      var client = stores.getIfAvailable();
      // Check the target type but keep the proxy so key operations still run through its advice.
      if (client != null
          && GrpcFactStore.class.isAssignableFrom(AopProxyUtils.ultimateTargetClass(client))) {
        return new FactStoreCryptoKeyRepository(client);
      }
      throw new IllegalStateException("Remote CryptoShred keys require a gRPC FactStore");
    }
  }
}
