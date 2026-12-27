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

import com.fasterxml.jackson.databind.BeanProperty;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.type.SimpleType;
import com.fasterxml.jackson.databind.type.TypeFactory;
import org.factcast.shred.keys.JDKCryptoKeyGenerator;
import org.junit.jupiter.api.Test;

class CryptoModuleTest {

  final TypeFactory types = TypeFactory.defaultInstance();
  final CryptoModule module =
      new CryptoModule(
          new JDKCryptoEngine(CryptoInitializationVector.of("mysecret")),
          new InMemCryptoKeyRepository(new JDKCryptoKeyGenerator()));

  @Test
  void deserializerRejectsRawContainerType() {
    var ctx = mock(DeserializationContext.class);
    when(ctx.getContextualType()).thenReturn(types.constructType(CryptoContainer.class));

    var uut = module.new CryptoContainerDeserializer();

    var failure =
        assertThrows(IllegalArgumentException.class, () -> uut.createContextual(ctx, null));
    assertTrue(failure.getMessage().contains("TypeReference"));
  }

  @Test
  void deserializerBindsContainedType() {
    var ctx = mock(DeserializationContext.class);
    when(ctx.getContextualType())
        .thenReturn(types.constructParametricType(CryptoContainer.class, String.class));

    var uut = module.new CryptoContainerDeserializer();

    assertNotSame(uut, uut.createContextual(ctx, null));
  }

  @Test
  void serializerRebindsForPropertyWithDifferentTypeArgument() {
    var uut = module.new CryptoContainerSerializer();
    var provider = mock(SerializerProvider.class);

    var bound = uut.createContextual(provider, property(String.class));

    assertNotSame(uut, bound);
    // Same type argument again: no need for another instance.
    assertSame(
        bound,
        ((CryptoModule.CryptoContainerSerializer) bound)
            .createContextual(provider, property(String.class)));
  }

  @Test
  void serializerKeepsItselfWithoutTypeArgument() {
    var uut = module.new CryptoContainerSerializer();
    // A type without bindings, as Jackson may produce for a raw declaration.
    var raw = SimpleType.constructUnsafe(CryptoContainer.class);
    var property = mock(BeanProperty.class);
    when(property.getType()).thenReturn(raw);

    assertSame(uut, uut.createContextual(mock(SerializerProvider.class), property));
  }

  private BeanProperty property(Class<?> typeArgument) {
    var type = types.constructParametricType(CryptoContainer.class, typeArgument);
    var property = mock(BeanProperty.class);
    when(property.getType()).thenReturn(type);
    return property;
  }
}
