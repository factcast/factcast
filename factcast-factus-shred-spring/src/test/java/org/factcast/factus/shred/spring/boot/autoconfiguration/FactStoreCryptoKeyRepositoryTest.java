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
import static org.mockito.Mockito.*;

import java.util.Optional;
import java.util.UUID;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.factus.shred.CryptoAlgorithm;
import org.factcast.factus.shred.CryptoEngine;
import org.factcast.factus.shred.CryptoSubjectId;
import org.factcast.factus.shred.keys.CryptoKeyRepository;
import org.factcast.factus.shred.keys.CryptoKeySize;
import org.factcast.factus.shred.keys.FactStoreCryptoKeyRepository;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class FactStoreCryptoKeyRepositoryTest {
  final CryptoKeyStore store = mock(CryptoKeyStore.class);

  @Test
  void defaultRepositoryUsesTheStoreForEveryOperation() {
    try (var context = clientContext()) {
      context.refresh();
      var repository = context.getBean(CryptoKeyRepository.class);
      assertThat(repository).isInstanceOf(FactStoreCryptoKeyRepository.class);
      UUID id = UUID.randomUUID();
      var subject = CryptoSubjectId.of(id);
      var algo = CryptoAlgorithm.of("AES");
      var size = CryptoKeySize.of(128);
      byte[] bytes = new byte[16];
      bytes[0] = (byte) 0xff;
      when(store.findKeyFor(id, "AES", 128)).thenReturn(Optional.empty(), Optional.of(bytes));
      when(store.getOrCreateKeyFor(id, "AES", 128)).thenReturn(bytes);

      assertThat(repository.findKeyFor(subject, algo, size)).isEmpty();
      assertThat(repository.getOrCreateKeyFor(subject, algo, size).getBytes())
          .containsExactly(bytes);
      assertThat(repository.findKeyFor(subject, algo, size).orElseThrow().getBytes())
          .containsExactly(bytes);
      verify(store, times(2)).findKeyFor(id, "AES", 128);
      verify(store).getOrCreateKeyFor(id, "AES", 128);
    }
  }

  @Test
  void customRepositoryTakesPrecedence() {
    try (var context = clientContext()) {
      var custom = mock(CryptoKeyRepository.class);
      context.registerBean("customRepository", CryptoKeyRepository.class, () -> custom);
      context.refresh();
      assertThat(context.getBean(CryptoKeyRepository.class)).isSameAs(custom);
    }
  }

  private AnnotationConfigApplicationContext clientContext() {
    var context = new AnnotationConfigApplicationContext();
    context.registerBean(CryptoKeyStore.class, () -> store);
    context.registerBean(CryptoEngine.class, () -> mock(CryptoEngine.class));
    context.register(CryptoShredAutoConfiguration.class);
    return context;
  }
}
