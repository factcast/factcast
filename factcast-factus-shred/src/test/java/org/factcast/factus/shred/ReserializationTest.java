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

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.core.util.JsonGeneratorDelegate;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.crypto.spec.IvParameterSpec;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyOperations;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKey;
import org.factcast.shred.keys.CryptoKeySize;
import org.factcast.shred.keys.JDKCryptoKeyGenerator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ReserializationTest {
  private static final TypeReference<CryptoContainer<List<String>>> TYPE = new TypeReference<>() {};
  private final CryptoKeyId id = new CryptoKeyId(UUID.randomUUID(), "AES", 256);
  private final CryptoKeyOperations store = mock(CryptoKeyOperations.class);
  private final ObjectMapper mapper = mapperFor(store);
  private byte[] original;
  private CryptoContainer<List<String>> replay;

  @BeforeEach
  void readEnvelope() throws Exception {
    byte[] key = newKey();
    when(store.getOrCreateKeyFor(id)).thenReturn(key);
    when(store.findKeyFor(id)).thenReturn(Optional.of(key));
    original =
        mapper.writeValueAsBytes(
            new CryptoContainer<>(
                List.of("alice@example.org"), CryptoSubjectId.of(id.subjectId())));
    verify(store).getOrCreateKeyFor(id);
    clearInvocations(store);
    replay = mapper.readValue(original, TYPE);
  }

  @AfterEach
  void replayNeverRequestsKeyCreation() {
    verify(store, never()).getOrCreateKeyFor(any());
  }

  @Test
  void preservesTheEnvelopeWhenTheKeyWasDeletedBeforeFirstAccess() throws Exception {
    when(store.findKeyFor(id)).thenReturn(Optional.empty());

    assertArrayEquals(original, mapper.writeValueAsBytes(replay));
    assertFalse(replay.isPresent());
  }

  @Test
  void preservesTheEnvelopeWhenTheKeyWasDeletedAfterDecryption() throws Exception {
    assertTrue(replay.isPresent());
    when(store.findKeyFor(id)).thenReturn(Optional.empty());

    assertArrayEquals(original, mapper.writeValueAsBytes(replay));
  }

  @Test
  void preservesCiphertextWhenTheEngineDecryptsInPlaceAndTheKeyIsDeleted() throws Exception {
    var engine =
        new JDKCryptoEngine(null, true) {
          @Override
          public byte[] decrypt(
              CryptoAlgorithm algorithm, CryptoKey key, byte[] input, IvParameterSpec iv) {
            var plaintext = super.decrypt(algorithm, key, input, iv);
            System.arraycopy(plaintext, 0, input, 0, plaintext.length);
            return Arrays.copyOf(input, plaintext.length);
          }
        };
    var reader =
        new ObjectMapper()
            .registerModule(new CryptoModule(engine, new FactStoreCryptoKeyRepository(store)));
    var value = reader.readValue(original, TYPE);
    verifyNoInteractions(store);

    assertEquals(List.of("alice@example.org"), value.get());
    when(store.findKeyFor(id)).thenReturn(Optional.empty());

    assertArrayEquals(original, mapper.writeValueAsBytes(value));
  }

  @Test
  void mutatingTheSourceBinaryNodeCannotChangeLazyDecryptionOrReplay() throws Exception {
    var tree = (ObjectNode) mapper.readTree(original);
    tree.put("enc", tree.required("enc").binaryValue());
    CryptoContainer<List<String>> value = mapper.readerFor(TYPE).readValue(tree);
    Arrays.fill(tree.required("enc").binaryValue(), (byte) 0);
    verifyNoInteractions(store);

    assertEquals(List.of("alice@example.org"), value.get());
    when(store.findKeyFor(id)).thenReturn(Optional.empty());

    assertArrayEquals(original, mapper.writeValueAsBytes(value));
  }

  @Test
  void aWriterCannotChangeTheSavedCiphertextForSubsequentReplays() throws Exception {
    when(store.findKeyFor(id)).thenReturn(Optional.empty());
    var output = new ByteArrayOutputStream();
    try (var writer =
        new JsonGeneratorDelegate(mapper.getFactory().createGenerator(output)) {
          @Override
          public void writeBinaryField(String name, byte[] data) throws IOException {
            super.writeBinaryField(name, data);
            if ("enc".equals(name)) Arrays.fill(data, (byte) 0);
          }
        }) {
      mapper.writeValue(writer, replay);
    }

    assertArrayEquals(original, output.toByteArray());
    assertArrayEquals(original, mapper.writeValueAsBytes(replay));
  }

  @Test
  void neverPublishesCachedPlaintextUnderAReplacementKey() throws Exception {
    replay.get().add("updated@example.org");
    when(store.findKeyFor(id)).thenReturn(Optional.of(newKey()));

    assertArrayEquals(original, mapper.writeValueAsBytes(replay));
  }

  @Test
  void checksTheWritingRepositoryWhenMappersUseDifferentStores() throws Exception {
    var other = mock(CryptoKeyOperations.class);
    when(other.findKeyFor(id)).thenReturn(Optional.of(newKey()));

    assertArrayEquals(original, mapperFor(other).writeValueAsBytes(replay));
    verify(other, never()).getOrCreateKeyFor(any());
  }

  @Test
  void reencryptsMutableValuesWithAFreshIvWhenTheKeyStillMatches() throws Exception {
    replay.get().add("updated@example.org");
    var copy = mapper.writeValueAsBytes(replay);

    assertNotEquals(mapper.readTree(original).get("iv"), mapper.readTree(copy).get("iv"));
    assertEquals(replay.get(), mapper.readValue(copy, TYPE).get());
  }

  @Test
  void propagatesLookupFailuresAfterDecryption() {
    assertTrue(replay.isPresent());
    var failure = new IllegalStateException("store unavailable");
    when(store.findKeyFor(id)).thenThrow(failure);

    var error = assertThrows(JsonMappingException.class, () -> mapper.writeValueAsBytes(replay));
    assertSame(failure, error.getCause());
  }

  @Test
  void concurrentWritersPreserveTheEnvelopeAfterDeletion() throws Exception {
    assertTrue(replay.isPresent());
    when(store.findKeyFor(id)).thenReturn(Optional.empty());
    var writers = Executors.newFixedThreadPool(4);
    try {
      Callable<byte[]> write = () -> mapper.writeValueAsBytes(replay);
      for (var copy : writers.invokeAll(Collections.nCopies(16, write), 10, TimeUnit.SECONDS)) {
        assertArrayEquals(original, copy.get());
      }
    } finally {
      writers.shutdownNow();
    }
  }

  private static ObjectMapper mapperFor(CryptoKeyOperations keys) {
    return new ObjectMapper()
        .registerModule(
            new CryptoModule(
                new JDKCryptoEngine(null, true), new FactStoreCryptoKeyRepository(keys)));
  }

  private static byte[] newKey() {
    return new JDKCryptoKeyGenerator()
        .generateKey(CryptoAlgorithm.AES_CBC, CryptoKeySize.BIT_256)
        .getBytes();
  }
}
