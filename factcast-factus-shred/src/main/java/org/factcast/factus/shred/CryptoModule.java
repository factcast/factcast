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

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.BeanProperty;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationConfig;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.deser.ContextualDeserializer;
import com.fasterxml.jackson.databind.module.SimpleDeserializers;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.ContextualSerializer;
import com.fasterxml.jackson.databind.ser.Serializers;
import java.io.IOException;
import java.util.UUID;
import lombok.NonNull;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKeySize;
import org.factcast.shred.metrics.CryptoMetrics;

@SuppressWarnings("java:S1948")
public class CryptoModule extends SimpleModule {

  private final CryptoEngine engine;
  private final CryptoKeyRepository keyRepo;
  private final CryptoMetrics metrics;

  public CryptoModule(CryptoEngine engine, CryptoKeyRepository keyRepo) {
    this(engine, keyRepo, new CryptoMetrics.NOP());
  }

  public CryptoModule(
      @NonNull CryptoEngine engine,
      @NonNull CryptoKeyRepository keyRepo,
      @NonNull CryptoMetrics metrics) {
    this.engine = engine;
    this.keyRepo = keyRepo;
    this.metrics = metrics;
  }

  private static final String JSON_KEY_ENCRYPTED_BYTES = "enc";

  private static final String JSON_KEY_IV = "iv";

  private static final String JSON_KEY_SUBJECT_ID = "id";

  private static final String JSON_KEY_KEY_SIZE = "ksize";

  private static final String JSON_KEY_ALGO = "algo";

  private static CryptoKeyId validatedKeyId(UUID subjectId, String algorithm, int keySizeBits)
      throws JsonMappingException {
    try {
      return new CryptoKeyId(subjectId, algorithm, keySizeBits);
    } catch (IllegalArgumentException e) {
      throw invalid("algorithm or key size");
    }
  }

  private static byte[] validatedBinary(String field, byte[] bytes) throws JsonMappingException {
    if (bytes == null || bytes.length == 0) throw invalid(field);
    if (JSON_KEY_IV.equals(field) && bytes.length != 16) throw invalid(field);
    return bytes;
  }

  private static JsonMappingException invalid(String field) {
    // Parser locations and decoding exceptions can include the original payload.
    return new JsonMappingException(null, "Invalid CryptoShred " + field);
  }

  public class CryptoContainerDeserializer extends JsonDeserializer<CryptoContainer<?>>
      implements ContextualDeserializer {

    private final ObjectMapper owner;
    private final JavaType boundType;

    public CryptoContainerDeserializer() {
      this(null, null);
    }

    private CryptoContainerDeserializer(ObjectMapper owner, JavaType boundType) {
      this.owner = owner;
      this.boundType = boundType;
    }

    @Override
    public CryptoContainer<?> deserialize(JsonParser jp, DeserializationContext ctxt)
        throws IOException {
      JsonNode tree = ctxt.readTree(jp);
      if (!tree.isObject()) throw invalid("envelope");
      CryptoKeyId key = readKeyId(tree);
      byte[] encrypted = readBinary(tree, JSON_KEY_ENCRYPTED_BYTES);
      // Legacy data and custom engines may omit the IV. Explicit null is invalid.
      byte[] iv = tree.has(JSON_KEY_IV) ? readBinary(tree, JSON_KEY_IV) : null;

      return CryptoContainer.fromDeserialization(
          boundType,
          CryptoAlgorithm.of(key.algorithm()),
          CryptoKeySize.of(key.keySizeBits()),
          CryptoSubjectId.of(key.subjectId()),
          encrypted,
          iv,
          engine,
          keyRepo,
          metrics,
          jp.getCodec() instanceof ObjectMapper mapper ? mapper : owner);
    }

    private static CryptoKeyId readKeyId(JsonNode tree) throws JsonMappingException {
      // Application mappers can represent the same JSON integer as an int, long or BigInteger.
      JsonNode size = tree.path(JSON_KEY_KEY_SIZE);
      if (!size.isIntegralNumber() || !size.canConvertToInt() || size.intValue() < 1) {
        throw invalid("key size");
      }

      String subject = tree.path(JSON_KEY_SUBJECT_ID).textValue();
      if (subject == null) throw invalid(JSON_KEY_SUBJECT_ID);
      UUID id;
      try {
        id = UUID.fromString(subject);
      } catch (IllegalArgumentException e) {
        throw invalid(JSON_KEY_SUBJECT_ID);
      }
      // UUID.fromString also accepts abbreviated groups, which can alias a different spelling.
      if (!id.toString().equalsIgnoreCase(subject)) throw invalid(JSON_KEY_SUBJECT_ID);

      String algorithm = tree.path(JSON_KEY_ALGO).textValue();
      if (algorithm == null) throw invalid(JSON_KEY_ALGO);
      return validatedKeyId(id, algorithm, size.intValue());
    }

    private static byte[] readBinary(JsonNode tree, String field) throws JsonMappingException {
      JsonNode node = tree.path(field);
      if (!node.isTextual() && !node.isBinary()) throw invalid(field);
      byte[] bytes;
      try {
        bytes = node.binaryValue();
      } catch (IOException | IllegalArgumentException e) {
        throw invalid(field);
      }
      return validatedBinary(field, bytes);
    }

    @Override
    public JsonDeserializer<CryptoContainer<?>> createContextual(
        DeserializationContext ctx, BeanProperty prop) {
      JavaType type = ctx.getContextualType().getBindings().getBoundType(0);
      if (type == null) {
        throw new IllegalArgumentException(
            "Cannot infer the container's parameter type. Avoid using RAW-types or use 'new"
                + " TypeReference<CryptoContainer<String>>() {}' depending on your context.");
      }
      return new CryptoContainerDeserializer(owner, type);
    }
  }

  @SuppressWarnings("rawtypes")
  public class CryptoContainerSerializer extends JsonSerializer<CryptoContainer>
      implements ContextualSerializer {
    private final ObjectMapper owner;
    private final JavaType boundType;

    public CryptoContainerSerializer() {
      this(null, null);
    }

    private CryptoContainerSerializer(ObjectMapper owner, JavaType boundType) {
      this.owner = owner;
      this.boundType = boundType;
    }

    @Override
    public JsonSerializer<?> createContextual(SerializerProvider provider, BeanProperty property) {
      if (property == null || !property.getType().hasRawClass(CryptoContainer.class)) return this;
      // Jackson can reuse the same raw serializer for fields with different type arguments.
      JavaType type = property.getType().containedType(0);
      if (type == null || type.equals(boundType)) return this;
      return new CryptoContainerSerializer(owner, type);
    }

    @Override
    public void serialize(CryptoContainer value, JsonGenerator jgen, SerializerProvider serializers)
        throws IOException {

      // Reject unreadable selectors before a custom repository can create a key.
      var key =
          validatedKeyId(
              value.getSubjectId().getId(), value.getAlgo().getId(), value.getSize().asInt());
      var mapper = jgen.getCodec() instanceof ObjectMapper active ? active : owner;
      var result = value.encrypt(keyRepo, engine, mapper, boundType);
      // Validate custom engine output before writing any part of the envelope.
      byte[] encrypted = validatedBinary(JSON_KEY_ENCRYPTED_BYTES, result.encryptedBytes());
      byte[] iv = result.iv() == null ? null : validatedBinary(JSON_KEY_IV, result.iv().getIV());

      jgen.writeStartObject();
      jgen.writeStringField(JSON_KEY_ALGO, key.algorithm());
      writeKeySize(jgen, key.keySizeBits());
      jgen.writeStringField(JSON_KEY_SUBJECT_ID, key.subjectId().toString());
      jgen.writeBinaryField(JSON_KEY_ENCRYPTED_BYTES, encrypted);
      if (iv != null) jgen.writeBinaryField(JSON_KEY_IV, iv);
      jgen.writeEndObject();
    }

    private static void writeKeySize(JsonGenerator generator, int bits) throws IOException {
      // The envelope requires an integer even when the surrounding event quotes numbers.
      var feature = JsonWriteFeature.WRITE_NUMBERS_AS_STRINGS.mappedFeature();
      boolean quoted = generator.isEnabled(feature);
      if (quoted) generator.disable(feature);
      try {
        generator.writeNumberField(JSON_KEY_KEY_SIZE, bits);
      } finally {
        if (quoted) generator.enable(feature);
      }
    }
  }

  @Override
  public void setupModule(SetupContext context) {
    super.setupModule(context);
    // External streams may have no codec. Keep a separate fallback for each registration.
    ObjectMapper owner = context.getOwner();
    context.addSerializers(
        new Serializers.Base() {
          @Override
          public JsonSerializer<?> findSerializer(
              SerializationConfig config, JavaType type, BeanDescription description) {
            if (!type.isTypeOrSubTypeOf(CryptoContainer.class)) return null;
            // A typed root writer supplies its type here without a surrounding bean property.
            JavaType container = type.findSuperType(CryptoContainer.class);
            return new CryptoContainerSerializer(owner, container.containedType(0));
          }
        });
    var deserializers = new SimpleDeserializers();
    deserializers.addDeserializer(
        CryptoContainer.class, new CryptoContainerDeserializer(owner, null));
    context.addDeserializers(deserializers);
  }
}
