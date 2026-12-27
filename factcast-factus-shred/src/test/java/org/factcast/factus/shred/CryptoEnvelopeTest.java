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

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.spec.IvParameterSpec;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyOperations;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKey;
import org.factcast.shred.keys.CryptoKeySize;
import org.junit.jupiter.api.Test;

class CryptoEnvelopeTest {
  private static final TypeReference<CryptoContainer<String>> TYPE = new TypeReference<>() {};
  private static final String PRIVATE_VALUE = "private@example.org";

  private final CryptoKeyId id = new CryptoKeyId(UUID.randomUUID(), "AES", 256);
  private final CryptoKeyOperations keys = mock(CryptoKeyOperations.class);
  private final CryptoEngine engine = mock(CryptoEngine.class);
  private final ObjectMapper mapper =
      new ObjectMapper()
          .enable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION.mappedFeature())
          .registerModule(new CryptoModule(engine, new FactStoreCryptoKeyRepository(keys)));

  private ObjectNode envelope() {
    return mapper
        .createObjectNode()
        .put("id", id.subjectId().toString())
        .put("algo", id.algorithm())
        .put("ksize", id.keySizeBits())
        .put("enc", new byte[32])
        .put("iv", new byte[16]);
  }

  @Test
  void validatesMetadataButWaitsForFirstAccessToLookUpAndDecryptOnce() throws Exception {
    when(keys.findKeyFor(id)).thenReturn(Optional.of(new byte[32]));
    when(engine.decrypt(eq(CryptoAlgorithm.AES_CBC), any(), any(), any(IvParameterSpec.class)))
        .thenReturn(mapper.writeValueAsBytes(PRIVATE_VALUE));
    var tree = envelope();
    tree.putObject("future").put("version", 2);

    var value = mapper.readValue(tree.toString(), TYPE);
    assertEquals(id.subjectId(), value.getSubjectId().getId());
    assertEquals(id.algorithm(), value.getAlgo().getId());
    assertEquals(id.keySizeBits(), value.getSize().asInt());
    verifyNoInteractions(keys, engine);

    assertEquals(PRIVATE_VALUE, value.get());
    assertTrue(value.isPresent());
    assertEquals(PRIVATE_VALUE, value.get());
    verify(keys).findKeyFor(id);
    verify(engine).decrypt(eq(CryptoAlgorithm.AES_CBC), any(), any(), any(IvParameterSpec.class));
    verifyNoMoreInteractions(keys, engine);
  }

  @Test
  void acceptsBinaryNodesAndAnAbsentLegacyIvWithoutResolvingTheKey() throws Exception {
    var tree = envelope();
    tree.remove("iv");
    CryptoContainer<String> value = mapper.readerFor(TYPE).readValue(tree);
    verifyNoInteractions(keys, engine);

    when(keys.findKeyFor(id)).thenReturn(Optional.of(new byte[32]));
    when(engine.decrypt(any(), any(), any(), isNull()))
        .thenReturn(mapper.writeValueAsBytes(PRIVATE_VALUE));
    assertEquals(PRIVATE_VALUE, value.get());
    verify(engine).decrypt(any(), any(), eq(new byte[32]), isNull());
  }

  @Test
  void rejectsEmptyCiphertextBeforeWritingTheEnvelope() throws Exception {
    assertInvalidEngineOutput(new byte[0], null, "enc");
  }

  @Test
  void rejectsNullCiphertextBeforeWritingTheEnvelope() throws Exception {
    assertInvalidEngineOutput(null, null, "enc");
  }

  @Test
  void rejectsInvalidExplicitIvLengthsBeforeWritingTheEnvelope() throws Exception {
    for (int length : List.of(0, 12, 15, 17)) {
      assertInvalidEngineOutput(new byte[32], new IvParameterSpec(new byte[length]), "iv");
    }
  }

  private void assertInvalidEngineOutput(byte[] ciphertext, IvParameterSpec iv, String field)
      throws Exception {
    when(keys.getOrCreateKeyFor(id)).thenReturn(new byte[32]);
    when(engine.getInitVectorForEncryption()).thenReturn(iv);
    when(engine.encrypt(any(), any(), any(), any())).thenReturn(ciphertext);
    var value = new CryptoContainer<>(PRIVATE_VALUE, CryptoSubjectId.of(id.subjectId()));
    assertRejectedBeforeWrite(mapper, value, field);
  }

  private static void assertRejectedBeforeWrite(
      ObjectMapper writer, CryptoContainer<?> value, String field) throws Exception {
    var output = new ByteArrayOutputStream();
    try (var generator = writer.getFactory().createGenerator(output)) {
      var error =
          assertThrows(JsonMappingException.class, () -> writer.writeValue(generator, value));
      assertEquals("Invalid CryptoShred " + field, error.getOriginalMessage());
      assertFalse(error.getMessage().contains(PRIVATE_VALUE));
      assertNull(error.getCause());
    }
    assertEquals(0, output.size());
  }

  @Test
  void customEngineWithoutASeparateIvRoundTripsLazily() throws Exception {
    var ciphertext = new byte[32];
    var key = new byte[32];
    when(keys.getOrCreateKeyFor(id)).thenReturn(key);
    when(keys.findKeyFor(id)).thenReturn(Optional.of(key));
    // Older engines implement only the three-argument methods.
    when(engine.encrypt(any(), any(), any(), isNull())).thenCallRealMethod();
    when(engine.decrypt(any(), any(), any(), isNull())).thenCallRealMethod();
    when(engine.encrypt(any(), any(), any())).thenReturn(ciphertext);
    when(engine.decrypt(any(), any(), eq(ciphertext)))
        .thenReturn(mapper.writeValueAsBytes(PRIVATE_VALUE));

    var value = new CryptoContainer<>(PRIVATE_VALUE, CryptoSubjectId.of(id.subjectId()));
    var json = mapper.writeValueAsString(value);
    var tree = mapper.readTree(json);
    assertFalse(tree.has("iv"));
    assertArrayEquals(ciphertext, tree.required("enc").binaryValue());

    var replay = mapper.readValue(json, TYPE);
    verify(keys, never()).findKeyFor(any());
    assertEquals(PRIVATE_VALUE, replay.get());
    verify(keys).findKeyFor(id);
  }

  @Test
  void rejectsNonObjectEnvelopesBeforeKeyLookup() {
    for (String json : List.of("[]", "true", "42", "\"invalid\"")) {
      assertThrows(JsonMappingException.class, () -> mapper.readValue(json, TYPE));
    }
    verifyNoInteractions(keys, engine);
  }

  @Test
  void rejectsMissingFieldsAndExplicitNullsBeforeKeyLookup() {
    for (String field : List.of("id", "algo", "ksize", "enc")) {
      var tree = envelope();
      tree.remove(field);
      assertInvalid(tree);
      assertInvalid(envelope().putNull(field));
    }
    assertInvalid(envelope().putNull("iv"));
  }

  @Test
  void rejectsMalformedSubjectsAndSelectorsWithoutCoercion() {
    assertInvalid(envelope().put("id", PRIVATE_VALUE));
    assertInvalid(envelope().put("id", "1-2-3-4-5"));
    assertInvalid(envelope().put("id", 1));
    assertInvalid(envelope().put("algo", true));
    assertInvalid(envelope().put("algo", "AES-CBC"));
    assertInvalid(envelope().put("algo", "A".repeat(65)));
    assertInvalid(envelope().put("ksize", 65537));
  }

  @Test
  void rejectsInvalidAlgorithmsBeforeCallingACustomRepositoryOrEngine() throws Exception {
    for (String algorithm : List.of("", "1AES", "CUSTOM-V1", "A".repeat(65), PRIVATE_VALUE)) {
      assertInvalidSelector(algorithm, 256);
    }
  }

  @Test
  void rejectsOversizedKeysBeforeCallingACustomRepositoryOrEngine() throws Exception {
    assertInvalidSelector("CUSTOM", 65537);
  }

  private void assertInvalidSelector(String algorithm, int bits) throws Exception {
    var repository = mock(CryptoKeyRepository.class);
    // A custom repository and engine may accept selectors that the envelope reader rejects.
    when(repository.getOrCreateKeyFor(any(), any(), any()))
        .thenReturn(CryptoKey.fromBytes(new byte[32]));
    when(engine.encrypt(any(), any(), any(), any())).thenReturn(new byte[32]);
    var writer = new ObjectMapper().registerModule(new CryptoModule(engine, repository));
    var value =
        new CryptoContainer<>(
            PRIVATE_VALUE,
            CryptoSubjectId.of(id.subjectId()),
            CryptoAlgorithm.of(algorithm),
            CryptoKeySize.of(bits));

    assertRejectedBeforeWrite(writer, value, "algorithm or key size");
    verifyNoInteractions(repository, engine);
  }

  @Test
  void customRepositoryRoundTripsInclusiveSelectorLimitsWithLazyDecryption() throws Exception {
    var subject = CryptoSubjectId.of(id.subjectId());
    var algorithm = CryptoAlgorithm.of("A" + "9".repeat(63));
    var key = CryptoKey.fromBytes(new byte[32]);
    when(engine.encrypt(any(), eq(algorithm), eq(key), isNull())).thenReturn(new byte[32]);
    when(engine.decrypt(eq(algorithm), eq(key), any(), isNull()))
        .thenReturn(mapper.writeValueAsBytes(PRIVATE_VALUE));

    for (int bits : List.of(1, 65536)) {
      var size = CryptoKeySize.of(bits);
      var repository = mock(CryptoKeyRepository.class);
      var customMapper = new ObjectMapper().registerModule(new CryptoModule(engine, repository));
      when(repository.getOrCreateKeyFor(subject, algorithm, size)).thenReturn(key);
      when(repository.findKeyFor(eq(subject), eq(algorithm), any())).thenReturn(Optional.of(key));
      var value = new CryptoContainer<>(PRIVATE_VALUE, subject, algorithm, size);

      var json = customMapper.writeValueAsString(value);
      var replay = customMapper.readValue(json, TYPE);
      assertEquals(algorithm, replay.getAlgo());
      assertEquals(bits, replay.getSize().asInt());
      verify(repository).getOrCreateKeyFor(subject, algorithm, size);
      verifyNoMoreInteractions(repository);

      assertEquals(PRIVATE_VALUE, replay.get());
      verify(repository).findKeyFor(subject, algorithm, replay.getSize());
    }
  }

  @Test
  void acceptsInclusiveSelectorBoundariesWithoutConsultingTheEngine() throws Exception {
    for (int size : List.of(1, 65536)) {
      var tree = envelope().put("ksize", size).put("algo", "A" + "9".repeat(63));
      assertEquals(size, mapper.readValue(tree.toString(), TYPE).getSize().asInt());
    }
    verifyNoInteractions(keys, engine);
  }

  @Test
  void rejectsInvalidBinaryFieldsWithoutEchoingTheInput() {
    for (String field : List.of("enc", "iv")) {
      assertInvalid(envelope().put(field, PRIVATE_VALUE));
      assertInvalid(envelope().put(field, ""));
      assertInvalid(envelope().put(field, 42));
      assertInvalid(envelope().put(field, false));
      assertInvalid(envelope().set(field, mapper.createObjectNode()));
      assertInvalid(envelope().set(field, mapper.createArrayNode()));
    }
    assertInvalid(envelope().put("iv", new byte[17]));
  }

  private void assertInvalid(ObjectNode tree) {
    tree.put("other", PRIVATE_VALUE);
    var error =
        assertThrows(JsonMappingException.class, () -> mapper.readValue(tree.toString(), TYPE));
    assertFalse(error.getMessage().contains(PRIVATE_VALUE));
    assertNull(error.getCause());
    verifyNoInteractions(keys, engine);
  }
}
