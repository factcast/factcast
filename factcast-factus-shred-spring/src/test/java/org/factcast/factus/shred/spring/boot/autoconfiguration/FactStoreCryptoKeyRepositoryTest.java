/*
 * Copyright © 2017-2024 factcast.org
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.aopalliance.intercept.MethodInterceptor;
import org.factcast.client.grpc.GrpcFactStore;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.core.store.FactStore;
import org.factcast.factus.shred.CryptoEngine;
import org.factcast.factus.shred.CryptoKeyRepository;
import org.factcast.factus.shred.CryptoSubjectId;
import org.factcast.factus.shred.FactStoreCryptoKeyRepository;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKeySize;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

class FactStoreCryptoKeyRepositoryTest {
  final CryptoKeyStore store = mock(CryptoKeyStore.class);

  @Test
  void defaultRepositoryUsesTheStoreForEveryOperation() {
    try (var context = clientContext()) {
      context.refresh();
      var repository = context.getBean(CryptoKeyRepository.class);
      assertThat(repository).isInstanceOf(FactStoreCryptoKeyRepository.class);
      UUID id = UUID.randomUUID();
      var keyId = new CryptoKeyId(id, "AES", 128);
      var subject = CryptoSubjectId.of(id);
      var algo = CryptoAlgorithm.of("AES");
      var size = CryptoKeySize.of(128);
      byte[] bytes = new byte[16];
      bytes[0] = (byte) 0xff;
      when(store.findKeyFor(keyId)).thenReturn(Optional.empty(), Optional.of(bytes));
      when(store.getOrCreateKeyFor(keyId)).thenReturn(bytes);

      assertThat(repository.findKeyFor(subject, algo, size)).isEmpty();
      assertThat(repository.getOrCreateKeyFor(subject, algo, size).getBytes())
          .containsExactly(bytes);
      assertThat(repository.findKeyFor(subject, algo, size).orElseThrow().getBytes())
          .containsExactly(bytes);
      verify(store, times(2)).findKeyFor(keyId);
      verify(store).getOrCreateKeyFor(keyId);
    }
  }

  @Test
  void remoteModeRoutesKeyOperationsThroughTheGrpcProxy() {
    try (var context = clientContext()) {
      enableRemoteKeys(context);
      var client = mock(GrpcFactStore.class);
      var calls = new ArrayList<String>();
      var factory = new ProxyFactory(client);
      factory.setInterfaces(FactStore.class);
      factory.addAdvice(
          (MethodInterceptor)
              invocation -> {
                calls.add(invocation.getMethod().getName());
                return invocation.proceed();
              });
      var proxy = (FactStore) factory.getProxy();
      assertThat(proxy).isNotInstanceOf(GrpcFactStore.class);
      context.registerBean(FactStore.class, () -> proxy);
      context.refresh();

      var subject = CryptoSubjectId.of(UUID.randomUUID());
      var id = new CryptoKeyId(subject.getId(), "AES", 256);
      when(client.findKeyFor(id)).thenReturn(Optional.empty());
      when(client.getOrCreateKeyFor(id)).thenReturn(new byte[32]);
      var repository = context.getBean(CryptoKeyRepository.class);
      assertThat(repository.findKeyFor(subject, CryptoAlgorithm.AES_CBC, CryptoKeySize.BIT_256))
          .isEmpty();
      repository.getOrCreateKeyFor(subject, CryptoAlgorithm.AES_CBC, CryptoKeySize.BIT_256);

      assertThat(calls).containsSubsequence("findKeyFor", "getOrCreateKeyFor");
      verifyNoInteractions(store);
    }
  }

  @Test
  void remoteModeRejectsANonGrpcStoreInsteadOfUsingLocalKeys() {
    try (var context = clientContext()) {
      enableRemoteKeys(context);
      context.registerBean(FactStore.class, () -> mock(FactStore.class));
      assertThatThrownBy(context::refresh)
          .hasRootCauseMessage("Remote CryptoShred keys require a gRPC FactStore");
      verifyNoInteractions(store);
    }
  }

  @Test
  void customRepositoryTakesPrecedence() {
    try (var context = clientContext()) {
      enableRemoteKeys(context);
      var custom = mock(CryptoKeyRepository.class);
      context.registerBean("customRepository", CryptoKeyRepository.class, () -> custom);
      context.refresh();
      assertThat(context.getBean(CryptoKeyRepository.class)).isSameAs(custom);
    }
  }

  @Test
  void remoteModeUsesTheGrpcClientWithoutALocalStore() {
    try (var context = new AnnotationConfigApplicationContext()) {
      enableRemoteKeys(context);
      var client = mock(GrpcFactStore.class);
      context.registerBean(FactStore.class, () -> client);
      context.registerBean(CryptoEngine.class, () -> mock(CryptoEngine.class));
      context.register(
          GrpcCryptoKeyRepositoryAutoConfiguration.class, CryptoShredAutoConfiguration.class);
      context.refresh();
      UUID subject = UUID.randomUUID();
      when(client.getOrCreateKeyFor(new CryptoKeyId(subject, "AES", 256)))
          .thenReturn(new byte[] {1, 2, 3});
      var repository = context.getBean(CryptoKeyRepository.class);
      assertThat(
              repository
                  .getOrCreateKeyFor(
                      CryptoSubjectId.of(subject), CryptoAlgorithm.AES_CBC, CryptoKeySize.BIT_256)
                  .getBytes())
          .containsExactly(1, 2, 3);
      assertThat(context.getBeansOfType(CryptoKeyStore.class)).isEmpty();
    }
  }

  private void enableRemoteKeys(AnnotationConfigApplicationContext context) {
    context
        .getEnvironment()
        .getPropertySources()
        .addFirst(
            new MapPropertySource(
                "client", Map.of("factcast.factus.cryptoshred.grpc.enabled", "true")));
  }

  private AnnotationConfigApplicationContext clientContext() {
    var context = new AnnotationConfigApplicationContext();
    context.registerBean(CryptoKeyStore.class, () -> store);
    context.registerBean(CryptoEngine.class, () -> mock(CryptoEngine.class));
    context.register(
        GrpcCryptoKeyRepositoryAutoConfiguration.class, CryptoShredAutoConfiguration.class);
    return context;
  }
}
