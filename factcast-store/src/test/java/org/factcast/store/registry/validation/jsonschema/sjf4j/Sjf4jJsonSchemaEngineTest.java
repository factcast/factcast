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
package org.factcast.store.registry.validation.jsonschema.sjf4j;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Only what is specific to this engine, see JsonSchemaEngineTest and EveritComparisonTest. */
class Sjf4jJsonSchemaEngineTest {

  private final Sjf4jJsonSchemaEngine underTest = new Sjf4jJsonSchemaEngine();

  @Test
  void describesErrors() {
    List<String> errors =
        underTest
            .compile(
                """
                {
                  "properties": {
                    "a": {"type": "string"},
                    "b": {"type": "integer"},
                    "c": {"minimum": 3},
                    "d": {"enum": ["x", "y"]},
                    "e": {"format": "date"},
                    "f": {"format": "email", "pattern": "^a"},
                    "g": {"maxLength": 2}
                  },
                  "required": ["z"],
                  "additionalProperties": false
                }
                """)
            .validate(
                """
                {"a": 1, "b": 1.0, "c": 2, "d": "z", "e": "today", "f": "b", "g": "abc", "h": null}
                """);

    assertThat(errors)
        .containsExactlyInAnyOrder(
            "#: missing required property 'z'",
            "#/a: expected type string, found NUMBER",
            "#/b: expected type integer, found NUMBER",
            "#/c: expected number >= 3, found 2",
            "#/d: expected one of [x, y], found z",
            "#/e: expected string matching format 'date'",
            "#/f: expected string matching pattern '^a'",
            "#/f: expected string matching format 'email'",
            "#/g: expected string length <= 2, found 3",
            "#/h: is not allowed");
  }

  @Test
  void doesNotConfusePatternsWithFormats() {
    var schema = underTest.compile("{\"properties\": {\"a\": {\"pattern\": \"date\"}}}");

    assertThat(schema.validate("{\"a\": \"my date\"}")).isEmpty();
    assertThat(schema.validate("{\"a\": \"2026-09-16\"}"))
        .containsExactly("#/a: expected string matching pattern 'date'");
  }
}
