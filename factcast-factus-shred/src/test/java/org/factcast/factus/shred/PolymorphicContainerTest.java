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

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.Serializable;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.factcast.shred.keys.JDKCryptoKeyGenerator;
import org.junit.jupiter.api.Test;

class PolymorphicContainerTest {
  @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
  @JsonSubTypes({
    @JsonSubTypes.Type(value = Email.class, name = "email"),
    @JsonSubTypes.Type(value = Phone.class, name = "phone")
  })
  interface Contact {}

  record Email(String address) implements Contact {}

  record Phone(String number) implements Contact {}

  record UserRegistered(
      CryptoContainer<List<Contact>> contacts, CryptoContainer<Map<String, Contact>> preferred) {}

  private static final TypeReference<CryptoContainer<List<Contact>>> TYPE =
      new TypeReference<>() {};
  private final List<Contact> contacts = List.of(new Email("alice@example.org"), new Phone("123"));
  private final CryptoSubjectId owner = CryptoSubjectId.of(UUID.randomUUID());
  private final CryptoKeyRepository keys =
      spy(new InMemCryptoKeyRepository(new JDKCryptoKeyGenerator()));
  private final ObjectMapper mapper =
      new ObjectMapper().registerModule(new CryptoModule(new JDKCryptoEngine(null, true), keys));

  @Test
  void eventPropertiesKeepTheirOwnElementTypesAndDecryptLazily() throws Exception {
    var preferred = Map.of("work", contacts.get(0));
    var event =
        new UserRegistered(
            new CryptoContainer<>(contacts, owner), new CryptoContainer<>(preferred, owner));

    var json = mapper.writeValueAsBytes(event);
    clearInvocations(keys);
    var replay = mapper.readValue(json, UserRegistered.class);

    verifyNoInteractions(keys);
    assertEquals(contacts, replay.contacts().get());
    assertEquals(preferred, replay.preferred().get());
  }

  @Test
  void explicitlyTypedRootPreservesPolymorphicElements() throws Exception {
    var value = new CryptoContainer<>(contacts, owner);

    var json = mapper.writerFor(TYPE).writeValueAsBytes(value);

    assertEquals(contacts, mapper.readValue(json, TYPE).get());
  }

  @Test
  void nonGenericInterfacePreservesConcreteFields() throws Exception {
    record Address(String city) implements Serializable {}
    record Event(CryptoContainer<Serializable> address) {}
    record ReadEvent(CryptoContainer<Address> address) {}

    var address = new Address("Leipzig");
    var json = mapper.writeValueAsBytes(new Event(new CryptoContainer<>(address, owner)));

    assertEquals(address, mapper.readValue(json, ReadEvent.class).address().get());
  }

  @Test
  void genericInterfacePreservesConcreteFieldsAndTypeArguments() throws Exception {
    interface Group<T> {}
    record NamedGroup<T>(String name, List<T> members) implements Group<T> {}
    record Event(CryptoContainer<Group<Contact>> group) {}
    record ReadEvent(CryptoContainer<NamedGroup<Contact>> group) {}

    var group = new NamedGroup<>("work", contacts);
    var json = mapper.writeValueAsBytes(new Event(new CryptoContainer<>(group, owner)));

    assertEquals(group, mapper.readValue(json, ReadEvent.class).group().get());
  }

  @Test
  void surroundingCollectionDoesNotBecomeTheProtectedValueType() throws Exception {
    record Event(List<CryptoContainer<List<Contact>>> groups) {}

    var event = new Event(List.of(new CryptoContainer<>(contacts, owner)));
    var replay = mapper.readValue(mapper.writeValueAsBytes(event), Event.class);

    assertEquals(contacts, replay.groups().get(0).get());
  }

  @Test
  void standaloneReplayUsesTheReadTypeEvenWithoutAPropertyOrTypedWriter() throws Exception {
    // Seed a readable envelope independently of the container's handling of generic types.
    var typedJson =
        mapper.writerFor(new TypeReference<List<Contact>>() {}).writeValueAsBytes(contacts);
    var original = new CryptoContainer<>(mapper.readTree(typedJson), owner);
    var replay = mapper.readValue(mapper.writeValueAsBytes(original), TYPE);
    assertEquals(contacts, replay.get());
    replay.get().add(new Phone("456"));
    clearInvocations(keys);

    var rewritten = mapper.writeValueAsBytes(replay);

    assertEquals(replay.get(), mapper.readValue(rewritten, TYPE).get());
    verify(keys, never()).getOrCreateKeyFor(any(), any(), any());
  }
}
