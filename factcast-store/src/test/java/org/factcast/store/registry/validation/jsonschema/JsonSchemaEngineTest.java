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
package org.factcast.store.registry.validation.jsonschema;

import static org.assertj.core.api.Assertions.*;

import java.util.List;
import org.factcast.store.StoreConfigurationProperties.ValidationStrategy;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What factcast expects from every {@link JsonSchemaEngine}. */
@ParameterizedClass
@EnumSource
class JsonSchemaEngineTest {

  @Parameter ValidationStrategy strategy;

  private JsonSchema compile(String schema) {
    return JsonSchemaEngines.forStrategy(strategy).compile(schema);
  }

  @Nested
  class WhenCompiling {
    @ParameterizedTest
    @ValueSource(
        strings = {
          "",
          "{",
          "[]",
          "true",
          "{\"type\": \"strin\"}",
          "{\"properties\": {\"a\": {\"$ref\": \"#/definitions/missing\"}}}",
          "{\"properties\": {\"a\": {\"$ref\": \"http://localhost:1/unreachable.json\"}}}"
        })
    void failsOnBrokenSchema(String schema) {
      assertThatThrownBy(() -> compile(schema))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("Cannot create schema from")
          .hasMessageContaining(schema);
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "\uFEFF{%s}",
          "/* comment */ {%s}",
          "{%s // comment\n}",
          "{%s # comment\n}",
          "{\"description\": \"line\n\tbreak\", %s}",
          "{\"description\": \"\\d+\", %s}"
        })
    void toleratesSchemasThatAreAlmostJson(String schema) {
      JsonSchema underTest =
          compile(schema.formatted("\"properties\": {\"a\": {\"type\": \"string\"}}"));

      assertThat(underTest.validate("{\"a\": 1}")).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
          "http://json-schema.org/draft-07/schema#",
          "http://json-schema.org/draft-04/schema#",
          "https://json-schema.org/draft/2020-12/schema",
          "http://localhost:1/my/own/meta-schema"
        })
    void doesNotNeedMetaSchema(String metaSchema) {
      JsonSchema schema =
          compile(
              """
              {"$schema": "%s", "properties": {"a": {"type": "string"}}}
              """
                  .formatted(metaSchema));

      assertThat(schema.validate("{\"a\": 1}")).hasSize(1);
    }
  }

  @Nested
  class WhenValidating {
    @Test
    void returnsNothingForValidObject() {
      JsonSchema schema = compile("{\"properties\": {\"a\": {\"type\": \"string\"}}}");

      assertThat(schema.validate("{\"a\": \"x\"}")).isEmpty();
    }

    @Test
    void reportsEveryViolationWithPointer() {
      JsonSchema schema =
          compile(
              """
              {
                "properties": {"a": {"type": "string"},
                               "b": {"items": {"type": "integer", "minimum": 3}}},
                "required": ["c"]
              }
              """);

      List<String> errors = schema.validate("{\"a\": 1, \"b\": [3, 2]}");

      assertThat(errors)
          .hasSize(3)
          .anyMatch(e -> e.startsWith("#: ") && e.contains("required") && e.contains("c"))
          .anyMatch(e -> e.startsWith("#/a: "))
          .anyMatch(e -> e.startsWith("#/b/1: ") && e.contains("3"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "[]", "1", "\"a\"", "null", "{", "is b0rken}", "{\"a\": 1e400}"})
    void failsIfPayloadIsNoJsonObject(String payload) {
      JsonSchema schema = compile("{}");

      assertThatThrownBy(() -> schema.validate(payload))
          .isInstanceOf(UnparseableJsonException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"a\": [1,,2]}", "{\"a\": [1,]}"})
    void failsIfArrayIsMalformed(String payload) {
      JsonSchema schema =
          compile("{\"properties\": {\"a\": {\"items\": {\"type\": \"integer\"}}}}");

      assertThatThrownBy(() -> schema.validate(payload))
          .isInstanceOf(UnparseableJsonException.class);
    }

    @Test
    void acceptsUnusuallyLargeFacts() {
      JsonSchema schema = compile("{\"properties\": {\"a\": {\"type\": \"string\"}}}");

      assertThat(schema.validate("{\"b\": " + "[".repeat(1_500) + "]".repeat(1_500) + "}"))
          .isEmpty();
      assertThat(schema.validate("{\"b\": 0." + "1".repeat(2_000) + "}")).isEmpty();
      assertThat(schema.validate("{\"b\": [1" + "0".repeat(2_000) + "]}")).isEmpty();
      assertThat(schema.validate("{\"" + "b".repeat(100_000) + "\": 1}")).isEmpty();
      assertThat(schema.validate("{\"a\": \"" + "a".repeat(21_000_000) + "\"}")).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "1|true",
          "-1|true",
          "9223372036854775807|true",
          "9223372036854775808|false",
          "1.0|false",
          "1e3|false",
          "1.5|false",
          "\"1\"|false"
        })
    void onlyIntegerLiteralsAreIntegers(String value, boolean valid) {
      JsonSchema schema = compile("{\"properties\": {\"a\": {\"type\": \"integer\"}}}");

      assertThat(schema.validate("{\"a\": " + value + "}").isEmpty()).isEqualTo(valid);
    }

    /** Within arrays and objects, 1 and 1.0 are not the same. */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = {
          "{\"enum\": [1]}|1|true",
          "{\"enum\": [[1]]}|[1]|true",
          "{\"enum\": [[1]]}|[1.0]|false",
          "{\"enum\": [[1.0]]}|[1.0]|true",
          "{\"enum\": [[1.0]]}|[1]|false",
          "{\"const\": {\"b\": 1}}|{\"b\": 1}|true",
          "{\"const\": {\"b\": 1}}|{\"b\": 1.0}|false",
          "{\"const\": {\"b\": 1.5}}|{\"b\": 1.5}|true",
          "{\"uniqueItems\": true}|[1.0, 2.0]|true",
          "{\"uniqueItems\": true}|[1.0, 1.0]|false",
          "{\"minimum\": 2}|1.0|false",
          "{\"multipleOf\": 2}|4.0|true"
        })
    void comparesNumbers(String keyword, String value, boolean valid) {
      JsonSchema schema = compile("{\"properties\": {\"a\": " + keyword + "}}");

      assertThat(schema.validate("{\"a\": " + value + "}").isEmpty()).isEqualTo(valid);
    }

    @Test
    void lastDuplicateKeyWins() {
      JsonSchema schema = compile("{\"properties\": {\"a\": {\"type\": \"string\"}}}");

      assertThat(schema.validate("{\"a\": 1, \"a\": \"x\"}")).isEmpty();
      assertThat(schema.validate("{\"a\": \"x\", \"a\": 1}")).hasSize(1);
    }
  }

  @Nested
  class WhenValidatingFormats {
    private boolean isValid(String metaSchema, String format, String value) {
      return compile(
              """
              {"$schema": "%s", "properties": {"a": {"type": "string", "format": "%s"}}}
              """
                  .formatted(metaSchema, format))
          .validate("{\"a\": \"" + value + "\"}")
          .isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
      "date-time, 2026-09-16T10:15:30Z, true",
      "date-time, 2026-09-16 10:15:30, false",
      "date, 2026-09-16, true",
      "date, 2026-13-16, false",
      "email, a@example.com, true",
      "email, a@, false",
      "hostname, example.com, true",
      "hostname, not_a_host, false",
      "ipv4, 127.0.0.1, true",
      "ipv4, 999.0.0.1, false",
      "ipv6, ::1, true",
      "ipv6, 127.0.0.1, false",
      "uri, https://example.com, true",
      "uri, relative/path, false",
      "uri, //example.com/path, false",
      "uri, http://[, false",
      "uri-reference, relative/path, true",
      "uri-reference, not a uri, false",
      "uri-template, '/a/{b}{?c,d}', true",
      "uri-template, /a/{b, false",
      "time, 10:15:30Z, true",
      "time, 10:15:30.123+01:00, true",
      "time, 10:15, false",
      "regex, ^a+$, true",
      "regex, a(, false",
      "json-pointer, '', true",
      "json-pointer, /a~0b/~1/0, true",
      "json-pointer, a/b, false",
      "json-pointer, /a~, false",
      "json-pointer, /a~2, false",
      "relative-json-pointer, 0, true",
      "relative-json-pointer, 12/a/b, true",
      "relative-json-pointer, 1#, true",
      "relative-json-pointer, 0/a, true",
      "relative-json-pointer, 01, false",
      "relative-json-pointer, /a, false",
      "relative-json-pointer, 1a, false",
      "relative-json-pointer, 1#a, false",
      // formats that are not known
      "uuid, not-a-uuid, true",
      "duration, 5 minutes, true",
      "my-own-format, whatever, true"
    })
    void validatesFormatsOfDraft7(String format, String value, boolean valid) {
      assertThat(isValid("http://json-schema.org/draft-07/schema#", format, value))
          .isEqualTo(valid);
    }

    @ParameterizedTest
    @CsvSource({
      "date, 2026-13-16, true",
      "uri, https://example.com, true",
      "uri, //example.com/path, true",
      "uri, relative/path, false",
      "json-pointer, a/b, false"
    })
    void validatesFormatsOfDraft6(String format, String value, boolean valid) {
      assertThat(isValid("http://json-schema.org/draft-06/schema#", format, value))
          .isEqualTo(valid);
    }

    @ParameterizedTest
    @CsvSource({
      "date, 2026-13-16, true",
      "uri, relative/path, true",
      "json-pointer, a/b, true",
      "ipv4, 999.0.0.1, false",
    })
    void validatesFormatsOfDraft4(String format, String value, boolean valid) {
      assertThat(isValid("http://json-schema.org/draft-04/schema#", format, value))
          .isEqualTo(valid);
    }
  }
}
