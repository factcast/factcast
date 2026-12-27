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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.spec.IvParameterSpec;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKey;
import org.factcast.shred.keys.CryptoKeySize;
import org.factcast.shred.keys.JDKCryptoKeyGenerator;
import org.factcast.shred.metrics.CryptoMetrics;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.*;
import org.mockito.ArgumentCaptor;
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

    var objectMapper = new ObjectMapper();
    var failure =
        assertThrows(JsonMappingException.class, () -> objectMapper.writeValueAsString(value));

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

  @Test
  void passesStoredInitVectorToEngine() {
    byte[] iv = new byte[16];
    iv[0] = 7;
    var key = CryptoKey.fromBytes(new byte[32]);
    when(keyRepo.findKeyFor(subjectId, algo, size)).thenReturn(Optional.of(key));
    var om = new ObjectMapper();
    when(engine.decrypt(eq(algo), eq(key), any(), any())).thenReturn("42".getBytes());

    var uut =
        CryptoContainer.<Integer>fromDeserialization(
            integerType, algo, size, subjectId, new byte[32], iv, engine, keyRepo, null, om);
    iv[0] = 8; // later changes of the source must not leak into the container

    assertEquals(42, uut.get());
    var captor = ArgumentCaptor.forClass(IvParameterSpec.class);
    verify(engine).decrypt(eq(algo), eq(key), any(), captor.capture());
    assertEquals(7, captor.getValue().getIV()[0]);
  }

  @Test
  void missingLegacyInitVectorIsRethrownWithoutMetrics() {
    when(keyRepo.findKeyFor(any(), any(), any()))
        .thenReturn(Optional.of(CryptoKey.fromBytes(new byte[32])));
    when(engine.decrypt(any(), any(), any(), isNull()))
        .thenThrow(new MissingLegacyInitVectorException());

    var uut = withoutMetrics();

    assertThrows(MissingLegacyInitVectorException.class, uut::get);
    verifyNoInteractions(mapper);
  }

  @Test
  void missingDigestAlgorithmIsReportedAsIllegalState() {
    var key = CryptoKey.fromBytes(new byte[32]);
    when(keyRepo.findKeyFor(subjectId, algo, size)).thenReturn(Optional.of(key));
    when(engine.decrypt(eq(algo), eq(key), any(), isNull())).thenReturn("42".getBytes());
    var uut =
        CryptoContainer.<Integer>fromDeserialization(
            integerType,
            algo,
            size,
            subjectId,
            new byte[32],
            null,
            engine,
            keyRepo,
            null,
            new ObjectMapper());

    try (var digest = mockStatic(MessageDigest.class, CALLS_REAL_METHODS)) {
      digest
          .when(() -> MessageDigest.getInstance("SHA-256"))
          .thenThrow(new NoSuchAlgorithmException("SHA-256"));

      var failure = assertThrows(IllegalStateException.class, uut::get);
      assertInstanceOf(NoSuchAlgorithmException.class, failure.getCause());
    }
  }

  @Test
  void referenceTypedValuesRoundtrip() throws Exception {
    record Event(CryptoContainer<AtomicReference<String>> value) {}

    var om = new ObjectMapper();
    om.registerModule(
        new CryptoModule(
            new JDKCryptoEngine("mysecret", true),
            new InMemCryptoKeyRepository(new JDKCryptoKeyGenerator())));
    var subject = CryptoSubjectId.of(UUID.randomUUID());
    var event = new Event(new CryptoContainer<>(new AtomicReference<>("alice"), subject));

    var json = om.writeValueAsString(event);
    var replay = om.readValue(json, Event.class);

    assertFalse(json.contains("alice"));
    assertEquals("alice", replay.value().get().get());
    // reserialization also takes the declared reference type
    var again = om.readValue(om.writeValueAsString(replay), Event.class);
    assertEquals("alice", again.value().get().get());
  }

  @Nested
  class WhenDecrypting {

    abstract class DecryptionTest {
      @Test
      void ignoresNullMetrics() {
        // must not throw NPE
        assertDoesNotThrow(() -> withoutMetrics().value());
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
        ObjectReader reader = mock(ObjectReader.class);
        when(mapper.readerFor(integerType)).thenReturn(reader);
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
