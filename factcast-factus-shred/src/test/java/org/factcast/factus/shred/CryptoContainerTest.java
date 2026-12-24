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
package org.factcast.factus.shred;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.type.TypeFactory;
import java.util.Optional;
import java.util.UUID;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKey;
import org.factcast.shred.keys.CryptoKeySize;
import org.factcast.shred.metrics.CryptoMetrics;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.*;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class CryptoContainerTest {
  @Mock CryptoEngine engine;
  @Mock CryptoKeyRepository keyRepo;
  @Mock CryptoMetrics metrics;
  @Mock ObjectMapper mapper;

  JavaType integerType = TypeFactory.defaultInstance().constructType(Integer.class);
  CryptoAlgorithm algo = CryptoAlgorithm.AES_CBC;
  CryptoKeySize size = CryptoKeySize.BIT_256;
  CryptoSubjectId subjectId = CryptoSubjectId.of(UUID.randomUUID());

  CryptoContainer<Integer> withoutMetrics() {
    return CryptoContainer.fromDeserialization(
        integerType, algo, size, subjectId, new byte[32], null, engine, keyRepo, null, mapper);
  }

  @Test
  void missingModuleFailsBeforeResolvingTheSubject() {
    var subject = CryptoSubjectId.of(() -> fail("Serialization must not resolve the owner"));
    var value = new CryptoContainer<>("alice@example.org", subject);

    var mapper = new ObjectMapper();
    var failure = assertThrows(JsonMappingException.class, () -> mapper.writeValueAsString(value));

    assertTrue(failure.getOriginalMessage().contains("CryptoModule"));
    assertFalse(failure.getMessage().contains("alice@example.org"));
  }

  @Test
  void missingModuleAlsoRejectsTypedSerializationBeforeLazyDecryption() {
    record Event(@JsonTypeInfo(use = JsonTypeInfo.Id.NAME) CryptoContainer<Integer> value) {}

    var event = new Event(withoutMetrics());
    var failure =
        assertThrows(JsonMappingException.class, () -> new ObjectMapper().writeValueAsBytes(event));

    assertTrue(failure.getOriginalMessage().contains("CryptoModule"));
    verifyNoInteractions(keyRepo, engine, mapper);
  }

  @Nested
  class WhenDecrypting {

    abstract class DecryptionTest {
      @Test
      void ignoresNullMetrics() {
        // must not throw NPE
        withoutMetrics().value();
      }
    }

    @Nested
    class WithDecryptionFailure extends DecryptionTest {
      @BeforeEach
      void setup() {
        when(keyRepo.findKeyFor(any(), any(), any()))
            .thenReturn(Optional.of(mock(CryptoKey.class)));
        when(engine.decrypt(any(), any(), any(), isNull())).thenThrow(IllegalStateException.class);
      }
    }

    @Nested
    class WithDecryptionSuccess extends DecryptionTest {
      @BeforeEach
      void setup() {
        when(keyRepo.findKeyFor(any(), any(), any()))
            .thenReturn(Optional.of(mock(CryptoKey.class)));
        when(engine.decrypt(any(), any(), any(), isNull())).thenReturn(new byte[32]);
        when(mapper.readerFor(integerType)).thenReturn(mock(ObjectReader.class));
      }
    }

    @Nested
    class WithMissingKey extends DecryptionTest {
      @BeforeEach
      void setup() {
        when(keyRepo.findKeyFor(any(), any(), any())).thenReturn(Optional.empty());
      }
    }
  }
}
