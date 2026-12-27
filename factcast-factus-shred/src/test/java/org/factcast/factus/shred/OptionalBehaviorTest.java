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

import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class OptionalBehaviorTest {

  static OptionalBehavior<String> of(String value) {
    return new OptionalBehavior<>() {
      @Override
      String value() {
        return value;
      }
    };
  }

  final OptionalBehavior<String> present = of("foo");
  final OptionalBehavior<String> empty = of(null);

  @Test
  void get() {
    assertEquals("foo", present.get());
    assertThrows(NoSuchElementException.class, empty::get);
  }

  @Test
  void isPresent() {
    assertTrue(present.isPresent());
    assertFalse(empty.isPresent());
  }

  @Test
  void ifPresent() {
    var seen = new AtomicReference<String>();
    empty.ifPresent(seen::set);
    assertNull(seen.get());
    present.ifPresent(seen::set);
    assertEquals("foo", seen.get());
  }

  @Test
  void filter() {
    assertThrows(NullPointerException.class, () -> present.filter(null));
    assertEquals(Optional.empty(), empty.filter(s -> true));
    assertEquals(Optional.of("foo"), present.filter("foo"::equals));
    assertEquals(Optional.empty(), present.filter("bar"::equals));
  }

  @Test
  void map() {
    assertThrows(NullPointerException.class, () -> present.map(null));
    assertEquals(Optional.empty(), empty.map(String::length));
    assertEquals(Optional.of(3), present.map(String::length));
    assertEquals(Optional.empty(), present.map(s -> null));
  }

  @Test
  void flatMap() {
    assertThrows(NullPointerException.class, () -> present.flatMap(null));
    assertEquals(Optional.empty(), empty.flatMap(s -> Optional.of(s.length())));
    assertEquals(Optional.of(3), present.flatMap(s -> Optional.of(s.length())));
    assertThrows(NullPointerException.class, () -> present.flatMap(s -> null));
  }

  @Test
  void orElse() {
    assertEquals("foo", present.orElse("bar"));
    assertEquals("bar", empty.orElse("bar"));
  }

  @Test
  void orElseGet() {
    assertEquals("foo", present.orElseGet(() -> fail("must not be called")));
    assertEquals("bar", empty.orElseGet(() -> "bar"));
  }

  @Test
  void orElseThrow() {
    assertEquals("foo", present.orElseThrow(IllegalStateException::new));
    assertThrows(IllegalStateException.class, () -> empty.orElseThrow(IllegalStateException::new));
  }
}
