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
package org.factcast.itests.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import java.util.Optional;
import java.util.UUID;
import org.factcast.core.Fact;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.core.store.FactStore;
import org.factcast.factus.event.EventSerializer;
import org.factcast.factus.shred.spring.boot.autoconfiguration.CryptoShredAutoConfiguration;
import org.factcast.itests.factus.event.UserRegistered;
import org.factcast.spring.boot.autoconfigure.core.FactCastAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class CryptoShredEventSerializerTest {
  private final CryptoKeyStore keys = mock(CryptoKeyStore.class);
  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  FactCastAutoConfiguration.class, CryptoShredAutoConfiguration.class))
          .withPropertyValues("factcast.factus.cryptoshred.useRandomInitVector=true")
          .withBean(FactStore.class, () -> mock(FactStore.class))
          .withBean(CryptoKeyStore.class, () -> keys);

  @ParameterizedTest
  @NullSource
  @EnumSource(
      value = DeserializationFeature.class,
      names = {"USE_LONG_FOR_INTS", "USE_BIG_INTEGER_FOR_INTS"})
  void roundTripsWithApplicationMapperSettingsWithoutChangingTheMapper(
      DeserializationFeature integerMode) {
    var mapper = new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
    if (integerMode != null) mapper.enable(integerMode);
    assertUserRoundTrip(mapper);
  }

  @Test
  void keepsKeySizeNumericWhenTheApplicationQuotesNumbers() throws Exception {
    var mapper = new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
    mapper.enable(JsonWriteFeature.WRITE_NUMBERS_AS_STRINGS.mappedFeature());

    assertUserRoundTrip(mapper);
    assertThat(mapper.writeValueAsString(42)).isEqualTo("\"42\"");
  }

  private void assertUserRoundTrip(ObjectMapper mapper) {
    var owner = UUID.randomUUID();
    var keyId = new CryptoKeyId(owner, "AES", 256);
    var key = new byte[32];
    when(keys.getOrCreateKeyFor(keyId)).thenReturn(key);
    when(keys.findKeyFor(keyId)).thenReturn(Optional.of(key));

    runner
        .withBean(ObjectMapper.class, () -> mapper)
        .run(
            context -> {
              assertThat(context).hasSingleBean(EventSerializer.class);
              var serializer = context.getBean(EventSerializer.class);
              var email = "alice@example.org";
              var json = serializer.serialize(new UserRegistered(owner, "alice", email));

              assertThat(json).doesNotContain(email);
              var tree = mapper.readTree(json);
              assertThat(tree.required("user_name").asText()).isEqualTo("alice");
              var size = tree.required("email").required("ksize");
              assertThat(size.isIntegralNumber()).isTrue();
              assertThat(size.intValue()).isEqualTo(256);
              assertThat(tree.required("email").required("enc").binaryValue()).isNotEmpty();
              assertThat(serializer.deserialize(UserRegistered.class, json).getEmail().get())
                  .isEqualTo(email);
              verify(keys).getOrCreateKeyFor(keyId);
              verify(keys).findKeyFor(keyId);
              assertThat(context.getBean(ObjectMapper.class)).isSameAs(mapper);
              assertThat(mapper.getRegisteredModuleIds()).isEmpty();
            });
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void defaultFactBuilderRejectsProtectedEventsWithLazyOrResolvedOwners(boolean resolve) {
    var event = new UserRegistered(UUID.randomUUID(), "alice", "alice@example.org");
    if (resolve) event.getEmail().getSubjectId().getId();

    assertThatThrownBy(() -> Fact.buildFrom(event).build())
        .isInstanceOf(JsonMappingException.class)
        .hasMessageContaining("CryptoModule")
        .hasMessageNotContaining("alice@example.org");
  }

  @Test
  void configuredBuilderRoundTripsAndDefaultBuilderRejectsReplayBeforeKeyLookup() {
    var owner = UUID.randomUUID();
    var keyId = new CryptoKeyId(owner, "AES", 256);
    var key = new byte[32];
    when(keys.getOrCreateKeyFor(keyId)).thenReturn(key);
    when(keys.findKeyFor(keyId)).thenReturn(Optional.of(key));

    runner.run(
        context -> {
          var serializer = context.getBean(EventSerializer.class);
          var email = "alice@example.org";
          var event = new UserRegistered(owner, "alice", email);
          var json = Fact.buildFrom(event).using(serializer).build().jsonPayload();
          assertThat(json).doesNotContain(email);
          var envelope = new ObjectMapper().readTree(json).required("email");
          assertThat(envelope.required("enc").binaryValue()).isNotEmpty();
          verify(keys).getOrCreateKeyFor(keyId);
          clearInvocations(keys);

          var replay = serializer.deserialize(UserRegistered.class, json);
          assertThatThrownBy(() -> Fact.buildFrom(replay).build())
              .isInstanceOf(JsonMappingException.class)
              .hasMessageContaining("CryptoModule");
          verifyNoInteractions(keys);
          assertThat(replay.getEmail().get()).isEqualTo(email);
          verify(keys).findKeyFor(keyId);
        });
  }

  @Test
  void preservesAnApplicationProvidedEventSerializer() {
    var custom = mock(EventSerializer.class);
    runner
        .withBean(EventSerializer.class, () -> custom)
        .run(
            context -> {
              assertThat(context).hasSingleBean(EventSerializer.class);
              assertThat(context.getBean(EventSerializer.class)).isSameAs(custom);
            });
  }
}
