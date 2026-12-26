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
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonSerializable;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.exc.InvalidDefinitionException;
import com.fasterxml.jackson.databind.jsontype.TypeSerializer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Optional;
import javax.crypto.spec.IvParameterSpec;
import lombok.Getter;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.factcast.shred.keys.CryptoAlgorithm;
import org.factcast.shred.keys.CryptoKey;
import org.factcast.shred.keys.CryptoKeySize;
import org.factcast.shred.metrics.CryptoMetrics;
import org.factcast.shred.metrics.DecryptionFailureReason;

@SuppressWarnings({"OptionalAssignedToNull", "java:S2789", "java:S2065", "java:S107"})
@Slf4j
public class CryptoContainer<T> extends OptionalBehavior<T> implements JsonSerializable {

  public CryptoContainer(@NonNull T value, @NonNull CryptoSubjectId subjectId) {
    this(value, subjectId, CryptoAlgorithm.AES_CBC, CryptoKeySize.BIT_256);
  }

  public CryptoContainer(
      @NonNull T value,
      @NonNull CryptoSubjectId subjectId,
      @NonNull CryptoAlgorithm algo,
      @NonNull CryptoKeySize size) {
    this.original = null;
    this.cachedValue = Optional.ofNullable(value);
    this.type = value.getClass();
    this.subjectId = subjectId;
    this.algo = algo;
    this.size = size;
  }

  private CryptoContainer(
      JavaType targetType,
      CryptoAlgorithm algo,
      CryptoKeySize size,
      CryptoSubjectId id,
      byte[] encrypted,
      byte[] iv,
      CryptoEngine engine,
      CryptoKeyRepository keyRepo,
      CryptoMetrics metrics,
      ObjectMapper om) {
    this.cachedValue = null;
    this.type = targetType.getRawClass();
    this.deserializationType = targetType;
    this.algo = algo;
    this.size = size;
    this.subjectId = id;
    this.engine = engine;
    this.keyRepo = keyRepo;
    this.metrics = metrics;
    this.mapper = om;
    // Jackson binary nodes can share their backing array with the caller.
    this.original =
        new EncryptionResult(encrypted.clone(), iv == null ? null : new IvParameterSpec(iv));
  }

  // set only on deserialization
  private transient CryptoEngine engine;
  private transient CryptoKeyRepository keyRepo;
  private transient CryptoMetrics metrics;
  private transient ObjectMapper mapper;
  private transient JavaType deserializationType;

  static <T> CryptoContainer<T> fromDeserialization(
      JavaType targetType,
      CryptoAlgorithm algorithm,
      CryptoKeySize keySize,
      CryptoSubjectId subjectId,
      @NonNull byte[] encrypted,
      byte[] iv,
      CryptoEngine engine,
      CryptoKeyRepository keyRepo,
      CryptoMetrics metrics,
      ObjectMapper om) {
    return new CryptoContainer<T>(
        targetType, algorithm, keySize, subjectId, encrypted, iv, engine, keyRepo, metrics, om);
  }

  @Getter private Class<?> type;

  @Getter private CryptoAlgorithm algo;

  @Getter private CryptoKeySize size;

  @Getter private CryptoSubjectId subjectId;

  @SuppressWarnings("java:S6218")
  record EncryptionResult(byte[] encryptedBytes, IvParameterSpec iv) {}

  // Keep the original envelope for lazy decryption and replay after key deletion.
  private final EncryptionResult original;

  // The fingerprint ties cached plaintext to its original key without retaining the key itself.
  private transient Optional<T> cachedValue;
  private transient byte[] decryptionKeyFingerprint;

  // CryptoModule's serializer takes precedence. Without it, stop Jackson before bean
  // introspection can trigger lazy decryption or write a payload without ciphertext.
  @Override
  public void serialize(JsonGenerator generator, SerializerProvider provider)
      throws JsonMappingException {
    throw missingModule(generator, provider);
  }

  @Override
  public void serializeWithType(
      JsonGenerator generator, SerializerProvider provider, TypeSerializer typeSerializer)
      throws JsonMappingException {
    throw missingModule(generator, provider);
  }

  private static JsonMappingException missingModule(
      JsonGenerator generator, SerializerProvider provider) {
    // Same exception as SerializerProvider.reportBadDefinition, but thrown here.
    return InvalidDefinitionException.from(
        generator,
        "Cannot serialize CryptoContainer. Register CryptoModule on the ObjectMapper or use "
            + "Fact.buildFrom(event).using(eventSerializer) with the configured Factus serializer.",
        provider.constructType(CryptoContainer.class));
  }

  @Override
  protected synchronized T value() {
    if (cachedValue == null) loadOrRevalidateKey();
    return cachedValue.orElse(null);
  }

  private Optional<CryptoKey> loadOrRevalidateKey() {
    if (cachedValue != null && cachedValue.isEmpty()) return Optional.empty();

    var key = keyRepo.findKeyFor(subjectId, algo, size);
    if (key.isEmpty() && metrics != null) metrics.notifyMissingKey();
    if (cachedValue == null) {
      // Reuse the lookup that decrypted the value when the first access is a serialization.
      cachedValue = key.map(this::decrypt);
      if (cachedValue.isEmpty()) return Optional.empty();
      decryptionKeyFingerprint = fingerprint(key.orElseThrow());
      return key;
    }
    return key.filter(this::matchesDecryptionKey);
  }

  private T decrypt(CryptoKey key) {
    byte[] decrypted;
    try {
      // An engine may decrypt in place. Never let plaintext overwrite the saved ciphertext.
      decrypted = engine.decrypt(algo, key, original.encryptedBytes().clone(), original.iv());
    } catch (MissingLegacyInitVectorException e) {
      // A missing client setting must not make a readable legacy value appear shredded.
      if (metrics != null) {
        metrics.notifyDecryptionFailure(DecryptionFailureReason.MISSING_LEGACY_IV);
      }
      throw e;
    } catch (Exception e) {
      reportFailure(DecryptionFailureReason.DECRYPTION_FAILED, e);
      return null;
    }

    T value;
    try {
      value = mapper.readerFor(deserializationType).readValue(decrypted);
    } catch (Exception e) {
      reportFailure(DecryptionFailureReason.DESERIALIZATION_FAILED, e);
      return null;
    }
    if (metrics != null) metrics.notifyDecryptionSuccess();
    return value;
  }

  private void reportFailure(DecryptionFailureReason reason, Exception failure) {
    // Exceptions can contain decrypted values. Only report the category and log the type.
    if (metrics != null) metrics.notifyDecryptionFailure(reason);
    log.warn("Failed to decrypt or deserialize protected value ({})", failure.getClass().getName());
  }

  private boolean matchesDecryptionKey(CryptoKey key) {
    return MessageDigest.isEqual(decryptionKeyFingerprint, fingerprint(key));
  }

  private static byte[] fingerprint(CryptoKey key) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(key.getBytes());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required to identify the decryption key", e);
    }
  }

  private byte[] serializeValue(ObjectMapper om, JavaType valueType)
      throws JsonProcessingException {
    T plaintext = value();
    if (valueType == null || !valueType.hasGenericTypes()) return om.writeValueAsBytes(plaintext);
    // Collections need their declared element types for subtype IDs. For generic POJOs, keep
    // those type arguments while also including fields defined only on the concrete class.
    if (!valueType.isContainerType() && !valueType.isReferenceType()) {
      valueType = om.getTypeFactory().constructSpecializedType(valueType, plaintext.getClass());
    }
    return om.writerFor(valueType).writeValueAsBytes(plaintext);
  }

  synchronized EncryptionResult encrypt(
      CryptoKeyRepository keyRepository,
      CryptoEngine engine,
      ObjectMapper om,
      JavaType declaredType)
      throws JsonProcessingException {
    CryptoKey key;
    byte[] bytes;
    if (original == null) {
      bytes = serializeValue(om, declaredType);
      key = keyRepository.getOrCreateKeyFor(subjectId, algo, size);
    } else {
      // Replay must never create a key, even if a different mapper writes the container.
      var existing = loadOrRevalidateKey();
      if (existing.isPresent() && keyRepository != keyRepo) {
        existing =
            keyRepository.findKeyFor(subjectId, algo, size).filter(this::matchesDecryptionKey);
      }
      if (existing.isEmpty()) {
        // A custom JSON writer must not be able to change subsequent replays.
        return new EncryptionResult(original.encryptedBytes().clone(), original.iv());
      }
      key = existing.orElseThrow();
      bytes = serializeValue(om, deserializationType);
    }
    IvParameterSpec iv = engine.getInitVectorForEncryption();
    return new EncryptionResult(engine.encrypt(bytes, algo, key, iv), iv);
  }
}
