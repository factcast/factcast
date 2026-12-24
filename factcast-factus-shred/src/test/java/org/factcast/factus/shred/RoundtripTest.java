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
package org.factcast.factus.shred;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.core.util.JsonGeneratorDelegate;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import lombok.*;
import nl.altindag.log.LogCaptor;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyOperations;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKey;
import org.factcast.shred.keys.CryptoKeySize;
import org.factcast.shred.keys.JDKCryptoKeyGenerator;
import org.factcast.shred.metrics.CryptoMetrics;
import org.factcast.shred.metrics.DecryptionFailureReason;
import org.junit.jupiter.api.*;

public class RoundtripTest {
  ObjectMapper om;
  private InMemCryptoKeyRepository keyRepository;

  @BeforeEach
  void setup() {
    CryptoEngine engine = new JDKCryptoEngine(CryptoInitializationVector.of("mysecret"));
    keyRepository = new InMemCryptoKeyRepository(new JDKCryptoKeyGenerator());
    om = new ObjectMapper();
    om.registerModule(new CryptoModule(engine, keyRepository));
  }

  @Test
  void mappingFailureReportsOnlyTheReasonAndLogsOnlyTheExceptionType() throws Exception {
    var metrics = mock(CryptoMetrics.class);
    var reader = metricsReader(metrics);
    String email = "alice@example.org";
    var value = new CryptoContainer<>(email, CryptoSubjectId.of(UUID.randomUUID()));
    String json = om.writeValueAsString(value);
    var replay = reader.readValue(json, new TypeReference<CryptoContainer<Integer>>() {});

    try (var logs = LogCaptor.forClass(CryptoContainer.class)) {
      assertFalse(replay.isPresent());

      verify(metrics).notifyDecryptionFailure(DecryptionFailureReason.DESERIALIZATION_FAILED);
      verifyNoMoreInteractions(metrics);
      assertEquals(1, logs.getLogEvents().size());
      var warning = logs.getLogEvents().get(0);
      assertEquals("WARN", warning.getLevel());
      assertTrue(warning.getThrowable().isEmpty());
      assertFalse(warning.getFormattedMessage().contains(email));
      assertTrue(warning.getFormattedMessage().contains("InvalidFormatException"));
    }
  }

  @Test
  void engineFailureReportsOnlyTheDecryptionReason() throws Exception {
    var metrics = mock(CryptoMetrics.class);
    var value = new CryptoContainer<>("alice@example.org", CryptoSubjectId.of(UUID.randomUUID()));
    var tree = (ObjectNode) om.readTree(om.writeValueAsBytes(value));
    tree.put("enc", new byte[1]);
    var replay =
        metricsReader(metrics)
            .readValue(tree.toString(), new TypeReference<CryptoContainer<String>>() {});

    assertFalse(replay.isPresent());
    verify(metrics).notifyDecryptionFailure(DecryptionFailureReason.DECRYPTION_FAILED);
    verifyNoMoreInteractions(metrics);
  }

  @Test
  void missingLegacyIvReportsItsOwnReasonAndStillThrows() throws Exception {
    var metrics = mock(CryptoMetrics.class);
    var value = new CryptoContainer<>("alice@example.org", CryptoSubjectId.of(UUID.randomUUID()));
    var tree = (ObjectNode) om.readTree(om.writeValueAsBytes(value));
    tree.remove("iv");
    var replay =
        metricsReader(metrics)
            .readValue(tree.toString(), new TypeReference<CryptoContainer<String>>() {});

    assertThrows(MissingLegacyInitVectorException.class, replay::isPresent);
    verify(metrics).notifyDecryptionFailure(DecryptionFailureReason.MISSING_LEGACY_IV);
    verifyNoMoreInteractions(metrics);
  }

  private ObjectMapper metricsReader(CryptoMetrics metrics) {
    return new ObjectMapper()
        .registerModule(new CryptoModule(new JDKCryptoEngine(null, true), keyRepository, metrics));
  }

  @Test
  void fixedIvIsStoredAlongsideUnmodifiedCiphertextAndCanBeOmittedOnOldData() throws Exception {
    var value = new CryptoContainer<>("Peter", CryptoSubjectId.of(UUID.randomUUID()));
    String json = om.writeValueAsString(value);
    assertEquals(json, om.writeValueAsString(value));
    var tree = (ObjectNode) om.readTree(json);
    assertArrayEquals(
        CryptoInitializationVector.of("mysecret").getBytes(), tree.required("iv").binaryValue());
    assertEquals(16, tree.required("enc").binaryValue().length);
    tree.remove("iv");
    var type = new TypeReference<CryptoContainer<String>>() {};
    assertEquals("Peter", om.readValue(tree.toString(), type).get());
  }

  @Test
  void randomIvChangesOnEveryWriteAndTakesPrecedenceOverTheConfiguredOne() throws Exception {
    var writer = mapper("mysecret", true);
    var reader = mapper(null, true);
    var value = new CryptoContainer<>("alice@example.org", CryptoSubjectId.of(UUID.randomUUID()));
    var first = writer.readTree(writer.writeValueAsBytes(value));
    var second = writer.readTree(writer.writeValueAsBytes(value));
    assertEquals(16, first.required("iv").binaryValue().length);
    assertNotEquals(first.required("iv"), second.required("iv"));
    assertNotEquals(first.required("enc"), second.required("enc"));
    var type = new TypeReference<CryptoContainer<String>>() {};
    assertEquals(value.get(), reader.readValue(first.toString(), type).get());
    assertEquals(value.get(), om.readValue(second.toString(), type).get());
  }

  @Test
  void formattingTheSubjectDoesNotSelectTheEncryptionKeyOwner() throws Exception {
    var initialOwner = UUID.randomUUID();
    var owner = new AtomicReference<>(initialOwner);
    var subject = CryptoSubjectId.of(owner::get);
    var value = new CryptoContainer<>("alice@example.org", subject);

    var formatted = String.valueOf(subject);
    var finalOwner = UUID.randomUUID();
    owner.set(finalOwner);

    var json = om.writeValueAsString(value);
    assertEquals(finalOwner.toString(), om.readTree(json).required("id").asText());
    assertEquals("CryptoSubjectId[redacted]", formatted);
    var previous = CryptoSubjectId.of(initialOwner);
    assertTrue(
        keyRepository
            .findKeyFor(previous, CryptoAlgorithm.AES_CBC, CryptoKeySize.BIT_256)
            .isEmpty());
    var replay = om.readValue(json, new TypeReference<CryptoContainer<String>>() {});
    assertEquals(value.get(), replay.get());
  }

  @Test
  void envelopeKeepsTheKeyOwnerWhenTheSupplierChangesDuringKeyCreation() throws Exception {
    var id = new CryptoKeyId(UUID.randomUUID(), "AES", 256);
    var owner = new AtomicReference<>(id.subjectId());
    var store = mock(CryptoKeyOperations.class);
    var key = new byte[32];
    when(store.getOrCreateKeyFor(id))
        .thenAnswer(
            invocation -> {
              owner.set(UUID.randomUUID());
              return key;
            });
    when(store.findKeyFor(id)).thenReturn(Optional.of(key));
    var mapper =
        new ObjectMapper()
            .registerModule(
                new CryptoModule(
                    new JDKCryptoEngine(null, true), new FactStoreCryptoKeyRepository(store)));
    var value = new CryptoContainer<>("alice@example.org", CryptoSubjectId.of(owner::get));

    var json = mapper.writeValueAsString(value);
    assertEquals(id.subjectId().toString(), mapper.readTree(json).required("id").asText());
    var replay = mapper.readValue(json, new TypeReference<CryptoContainer<String>>() {});
    assertEquals(value.get(), replay.get());
    verify(store).getOrCreateKeyFor(id);
    verify(store).findKeyFor(id);
    verifyNoMoreInteractions(store);
  }

  @Test
  void concurrentSerializationKeepsEachCiphertextPairedWithItsIv() throws Exception {
    var mapper = mapper(null, true);
    var type = new TypeReference<CryptoContainer<String>>() {};
    String email = "alice@example.org";
    var value = new CryptoContainer<>(email, CryptoSubjectId.of(UUID.randomUUID()));
    var shared = mapper.readValue(mapper.writeValueAsBytes(value), type);

    int writers = 4;
    var start = new CyclicBarrier(writers);
    var pool = Executors.newFixedThreadPool(writers);
    try {
      Callable<byte[]> serialize =
          () -> {
            start.await(5, TimeUnit.SECONDS);
            return mapper.writeValueAsBytes(shared);
          };
      var results =
          pool.invokeAll(Collections.nCopies(writers * 16, serialize), 15, TimeUnit.SECONDS);
      var ivs = new HashSet<String>();
      for (var result : results) {
        byte[] json = result.get();
        assertTrue(ivs.add(mapper.readTree(json).required("iv").asText()), "Repeated IV");
        assertEquals(email, mapper.readValue(json, type).get());
      }
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void reserializingALazyValueUsesTheOriginalIvToReadAndAFreshOneToWrite() throws Exception {
    var mapper = mapper(null, true);
    var type = new TypeReference<CryptoContainer<String>>() {};
    var original =
        mapper.writeValueAsString(
            new CryptoContainer<>("Peter", CryptoSubjectId.of(UUID.randomUUID())));
    var lazy = mapper.readValue(original, type);
    var copy = mapper.writeValueAsString(lazy);
    assertNotEquals(mapper.readTree(original).get("iv"), mapper.readTree(copy).get("iv"));
    assertEquals("Peter", mapper.readValue(copy, type).get());
  }

  @Test
  void reserializingAShreddedValuePreservesTheEnvelopeWithoutCreatingAKey() throws Exception {
    var id = CryptoSubjectId.of(UUID.randomUUID());
    var original = mapper(null, true).writeValueAsString(new CryptoContainer<>("Peter", id));
    keyRepository = new InMemCryptoKeyRepository(new JDKCryptoKeyGenerator());
    var metrics = mock(CryptoMetrics.class);
    var reader = metricsReader(metrics);
    var lazy = reader.readValue(original, new TypeReference<CryptoContainer<String>>() {});
    assertEquals(original, reader.writeValueAsString(lazy));
    assertFalse(lazy.isPresent());
    verify(metrics).notifyMissingKey();
    verifyNoMoreInteractions(metrics);
    assertTrue(
        keyRepository.findKeyFor(id, CryptoAlgorithm.AES_CBC, CryptoKeySize.BIT_256).isEmpty());
  }

  @Test
  void readsTheLegacyCryptoShredFixtureUsingOnlyTheConfiguredIv() throws Exception {
    // Historical fixture from CryptoShred PR #1465.
    var id = CryptoSubjectId.of(UUID.fromString("a1f6280b-eddf-454d-a2d1-15ed4c716e8e"));
    keyRepository =
        new InMemCryptoKeyRepository(
            (algorithm, size) ->
                CryptoKey.fromBase64("Mniow0ZBV2TEAUsoxH/hT+2e4yetncAjnpNCAHEbR+c="));
    keyRepository.getOrCreateKeyFor(id, CryptoAlgorithm.AES_CBC, CryptoKeySize.BIT_256);
    String legacy =
        """
        {"algo":"AES","ksize":256,"id":"a1f6280b-eddf-454d-a2d1-15ed4c716e8e","enc":"SylOMKTrag8qCH84xVhfqQ=="}
        """;
    var type = new TypeReference<CryptoContainer<String>>() {};
    assertEquals("Peter", mapper("mysecret", true).readValue(legacy, type).get());

    var reader = mapper(null, true);
    var unconfigured = reader.readValue(legacy, type);
    assertThrows(MissingLegacyInitVectorException.class, unconfigured::isPresent);
    assertThrows(MissingLegacyInitVectorException.class, unconfigured::get);

    keyRepository = new InMemCryptoKeyRepository(new JDKCryptoKeyGenerator());
    assertFalse(mapper(null, true).readValue(legacy, type).isPresent());
  }

  @Test
  void rejectsMalformedKeySizesWithoutCoercionOrTruncation() throws Exception {
    var value = new CryptoContainer<>("Peter", CryptoSubjectId.of(UUID.randomUUID()));
    var tree = (ObjectNode) om.readTree(om.writeValueAsBytes(value));
    tree.remove("ksize");
    assertInvalidKeySize(tree);

    for (String size :
        List.of(
            "null",
            "\"256\"",
            "true",
            "256.5",
            "0",
            "-1",
            "2147483648",
            "-2147483649",
            "18446744073709551872")) {
      tree.set("ksize", om.readTree(size));
      assertInvalidKeySize(tree);
    }
  }

  private void assertInvalidKeySize(ObjectNode tree) {
    var type = new TypeReference<CryptoContainer<String>>() {};
    var error =
        assertThrows(
            JsonMappingException.class,
            () -> om.readValue(tree.toString(), type),
            () -> "Unexpected result for ksize=" + tree.path("ksize"));
    assertEquals("Invalid CryptoShred key size", error.getOriginalMessage());
  }

  @Test
  void rejectsMalformedIvInsteadOfFallingBackToTheConfiguredOne() throws Exception {
    var value = new CryptoContainer<>("Peter", CryptoSubjectId.of(UUID.randomUUID()));
    var tree = (ObjectNode) om.readTree(om.writeValueAsString(value));
    var type = new TypeReference<CryptoContainer<String>>() {};
    tree.put("iv", new byte[15]);
    assertThrows(JsonMappingException.class, () -> om.readValue(tree.toString(), type));
    tree.putNull("iv");
    assertThrows(JsonMappingException.class, () -> om.readValue(tree.toString(), type));
  }

  @Test
  void fixedModeRequiresANonEmptyIv() {
    assertThrows(IllegalArgumentException.class, () -> new JDKCryptoEngine(null, false));
    assertThrows(IllegalArgumentException.class, () -> new JDKCryptoEngine("", false));
  }

  private ObjectMapper mapper(String legacyIv, boolean random) {
    return new ObjectMapper()
        .registerModule(new CryptoModule(new JDKCryptoEngine(legacyIv, random), keyRepository));
  }

  @Test
  void sharedModuleUsesTheActiveMapperForBothWritingAndLazyReading() throws Exception {
    record Address(String cityName) {}

    var module = new CryptoModule(new JDKCryptoEngine(null, true), keyRepository);
    var snakeCase =
        new ObjectMapper()
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .registerModule(module);
    var camelCase = new ObjectMapper().registerModule(module);
    var independentCamelCase = mapper(null, true);
    var independentSnakeCase =
        mapper(null, true).setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
    var type = new TypeReference<CryptoContainer<Address>>() {};
    var address = new Address("Leipzig");
    var value = new CryptoContainer<>(address, CryptoSubjectId.of(UUID.randomUUID()));

    // Independent peers prevent the same wrong mapper on both sides from hiding the mismatch.
    var lazy = camelCase.readValue(independentCamelCase.writeValueAsBytes(value), type);
    var camelJson = camelCase.writeValueAsBytes(value);
    var snakeJson = snakeCase.writeValueAsBytes(value);
    assertEquals(address, independentCamelCase.readValue(camelJson, type).get());
    assertEquals(address, independentSnakeCase.readValue(snakeJson, type).get());
    assertEquals(address, lazy.get());
  }

  @Test
  void mapperCopyUsesItsOwnSettingsForEncryptedValues() throws Exception {
    record Address(String cityName) {}

    var copy = om.copy().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
    var peer = mapper(null, true).setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
    var type = new TypeReference<CryptoContainer<Address>>() {};
    var address = new Address("Leipzig");
    var value = new CryptoContainer<>(address, CryptoSubjectId.of(UUID.randomUUID()));

    assertEquals(address, peer.readValue(copy.writeValueAsBytes(value), type).get());
    assertEquals(address, copy.readValue(peer.writeValueAsBytes(value), type).get());
  }

  @Test
  void onlyTheEnvelopeKeySizeOverridesQuotedNumbers() throws Exception {
    @JsonPropertyOrder({"before", "email", "after"})
    record Event(int before, CryptoContainer<String> email, int after) {}

    var email = new CryptoContainer<>("alice@example.org", CryptoSubjectId.of(UUID.randomUUID()));
    var event = new Event(1, email, 2);
    var writer = om.writer().with(JsonWriteFeature.WRITE_NUMBERS_AS_STRINGS.mappedFeature());
    var json = writer.writeValueAsString(event);
    var tree = om.readTree(json);

    assertEquals("1", tree.required("before").textValue());
    var size = tree.required("email").required("ksize");
    assertTrue(size.isIntegralNumber());
    assertEquals(256, size.intValue());
    assertEquals("2", tree.required("after").textValue());
    assertEquals(email.get(), om.readValue(json, Event.class).email().get());
  }

  @Test
  void restoresQuotedNumbersWhenWritingTheKeySizeFails() throws Exception {
    var feature = JsonWriteFeature.WRITE_NUMBERS_AS_STRINGS.mappedFeature();
    var value = new CryptoContainer<>("alice@example.org", CryptoSubjectId.of(UUID.randomUUID()));
    var output = new ByteArrayOutputStream();
    try (var generator =
        new JsonGeneratorDelegate(om.getFactory().createGenerator(output)) {
          @Override
          public void writeNumberField(String name, int number) throws IOException {
            if ("ksize".equals(name)) throw new IOException("Cannot write ksize");
            super.writeNumberField(name, number);
          }
        }) {
      generator.enable(feature);
      var failure = assertThrows(IOException.class, () -> om.writeValue(generator, value));
      assertEquals("Cannot write ksize", failure.getMessage());
      assertTrue(generator.isEnabled(feature));
    }
  }

  @Test
  void externalStreamsWithoutACodecUseTheMapperThatRegisteredTheModule() throws Exception {
    var factory = new JsonFactory();
    var bytes = new ByteArrayOutputStream();
    var value = new CryptoContainer<>("alice@example.org", CryptoSubjectId.of(UUID.randomUUID()));

    try (var generator = factory.createGenerator(bytes)) {
      om.writeValue(generator, value);
    }
    try (var parser = factory.createParser(bytes.toByteArray())) {
      var type = new TypeReference<CryptoContainer<String>>() {};
      assertEquals(value.get(), om.readValue(parser, type).get());
    }
  }

  @Test
  void preservesTheElementTypeWhenDecryptingAList() throws Exception {
    record Address(String city) {}

    var addresses = List.of(new Address("Leipzig"));
    var value = new CryptoContainer<>(addresses, CryptoSubjectId.of(UUID.randomUUID()));
    var type = new TypeReference<CryptoContainer<List<Address>>>() {};

    var replay = om.readValue(om.writeValueAsBytes(value), type);

    assertEquals(List.class, replay.getType());
    assertEquals("Leipzig", replay.get().get(0).city());
  }

  @Test
  void testHappyPath() throws Exception {
    // arrange

    CryptoSubjectId id = CryptoSubjectId.of(UUID.randomUUID());

    // act

    Foo foo = new Foo();
    foo.name = new CryptoContainer<>("Peter", id);

    String json = om.writeValueAsString(foo);

    Foo foo2 = om.readValue(json, Foo.class);

    assertEquals(foo.bar, foo2.bar);
    String fooName = foo.name.get();
    String foo2Name = foo2.name.get();
    assertEquals(fooName, foo2Name);

    Bar b = new Bar();
    b.pair = new CryptoContainer<>(new Pair<>("hubba", 77), id);
    json = om.writeValueAsString(b);
    Bar b2 = om.readValue(json, Bar.class);

    assertEquals(b.pair.get(), b2.pair.get());

    Baz baz = new Baz();
    baz.name = new CryptoContainer<>("Peter", id);
    baz.pair = new CryptoContainer<>(new Pair<>("hubba", 77), id);
    json = om.writeValueAsString(baz);
    Baz baz2 = om.readValue(json, Baz.class);

    assertEquals(baz.name.get(), baz2.name.get());
    assertEquals(baz.pair.get(), baz2.pair.get());

    CryptoContainer<String> c = new CryptoContainer<>("hubbi", id);
    json = om.writeValueAsString(c);
    // if we need to deserialize a container without a surrounding bean (so without
    // type info), we need to pass a type-reference
    CryptoContainer<String> c2 =
        om.readValue(json, new TypeReference<CryptoContainer<String>>() {});
    assertEquals(String.class, c2.get().getClass());
    assertEquals("hubbi", c2.get());
  }

  @Test
  void testDeAndReSerialization() throws Exception {
    // arrange

    CryptoSubjectId id = CryptoSubjectId.of(UUID.randomUUID());
    Foo foo = new Foo();
    foo.name = new CryptoContainer<>("Peter", id);
    // just need a crypto-json that can be deserialized for later
    String json = om.writeValueAsString(foo);

    // act

    final Foo deserializedFoo = om.readValue(json, new TypeReference<Foo>() {});
    // not accessing deserializedFoo.name here, so that the lazy decryption does not occur
    final String reserializedFoo = om.writeValueAsString(deserializedFoo);

    // assert that it worked and we got a result and no exception

    assertNotNull(reserializedFoo);
  }

  @Data
  public static class Foo {
    int bar = 7;
    CryptoContainer<String> name;
  }

  @Data
  public static class Bar {
    int bar = 7;
    CryptoContainer<Pair<String, Integer>> pair;
  }

  @Data
  public static class Baz {
    CryptoContainer<String> name;
    CryptoContainer<Pair<String, Integer>> pair;
  }

  @AllArgsConstructor
  @NoArgsConstructor
  @Getter
  @EqualsAndHashCode
  public static class Pair<K, V> {
    K left;
    V right;
  }
}
