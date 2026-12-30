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
package org.factcast.store.registry.validation.jsonschema.upgrade;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** That the meaning of schemas does not change is covered by EveritComparisonTest. */
class SchemaUpgraderTest {

  private static final ObjectMapper OM = new ObjectMapper();

  @SneakyThrows
  private static JsonNode upgrade(String schema) {
    return SchemaUpgrader.upgrade(
        schema, (target, format) -> target.put("x-format", format.draft() + ":" + format.name()));
  }

  @SneakyThrows
  private static void assertUpgraded(String schema, String expected) {
    assertThat(upgrade(schema)).isEqualTo(OM.readTree(expected));
  }

  @Test
  void keepsOnlyWhatIsRelevant() {
    assertUpgraded(
        """
        {"$schema": "http://json-schema.org/draft-07/schema#", "$id": "http://localhost/a",
         "title": "A", "$comment": "B", "properties": {"title": {"default": 1, "type": "string"}},
         "definitions": {"unused": {"type": "string"}}, "x-custom": {"minLength": 1}}
        """,
        """
        {"properties": {"title": {"type": "string"}}}
        """);
  }

  @Test
  void movesReferencedSchemasToDefinitions() {
    assertUpgraded(
        """
        {"definitions": {"a b": {"$id": "#x", "properties": {"b": {"$ref": "#/definitions/c"}}},
                         "c": {"$ref": "#"}},
         "properties": {"d": {"$ref": "#/definitions/a%20b", "type": "string"},
                        "e": {"$ref": "#x"}, "f": {"$ref": "#/definitions/c"}}}
        """,
        """
        {"properties": {"d": {"$ref": "#/$defs/0"}, "e": {"$ref": "#/$defs/1"},
                        "f": {"$ref": "#/$defs/2"}},
         "$defs": {"0": {"properties": {"b": {"$ref": "#/$defs/2"}}},
                   "1": {"properties": {"b": {"$ref": "#/$defs/2"}}},
                   "2": {"$ref": "#"}}}
        """);
  }

  @Test
  void upgradesTuples() {
    assertUpgraded(
        """
        {"items": [{"type": "string"}, true], "additionalItems": false}
        """,
        """
        {"prefixItems": [{"type": "string"}, true], "items": false}
        """);
    assertUpgraded("{\"items\": {}, \"additionalItems\": false}", "{\"items\": {}}");
    assertUpgraded("{\"items\": [], \"additionalItems\": false}", "{}");
  }

  @Test
  void upgradesDependencies() {
    assertUpgraded(
        """
        {"dependencies": {"a": ["b"], "c": {"required": ["d"]}}}
        """,
        """
        {"dependentRequired": {"a": ["b"]}, "dependentSchemas": {"c": {"required": ["d"]}}}
        """);
  }

  @Test
  void upgradesExclusiveLimitsOfDraft4() {
    assertUpgraded(
        """
        {"$schema": "http://json-schema.org/draft-04/schema#",
         "allOf": [{"minimum": 1, "exclusiveMinimum": true, "maximum": 9, "exclusiveMaximum": false},
                   {"exclusiveMinimum": true}]}
        """,
        """
        {"allOf": [{"exclusiveMinimum": 1, "maximum": 9}, {}]}
        """);
  }

  @Test
  void ignoresKeywordsOfLaterDrafts() {
    String keywords =
        """
        "const": 1, "contains": false, "propertyNames": false, "if": true, "then": false,
         "unevaluatedProperties": false, "prefixItems": [false], "dependentRequired": {"a": ["b"]}}
        """;
    assertUpgraded("{\"$schema\": \"http://json-schema.org/draft-04/schema#\", " + keywords, "{}");
    assertUpgraded(
        "{\"$schema\": \"http://json-schema.org/draft-06/schema#\", " + keywords,
        "{\"const\": 1, \"contains\": false, \"propertyNames\": false}");
    assertUpgraded(
        "{" + keywords,
        """
        {"const": 1, "contains": false, "propertyNames": false, "if": true, "then": false}
        """);
  }

  @Test
  void doesNotCareAboutIdentifiersInUnknownKeywords() {
    assertUpgraded(
        """
        {"$schema": "http://json-schema.org/draft-04/schema#", "const": {"id": "http://["}}
        """,
        "{}");
  }

  @Test
  void writesKnownFormats() {
    assertUpgraded(
        """
        {"allOf": [{"format": "date"}, {"format": "uuid"}]}
        """,
        """
        {"allOf": [{"x-format": "DRAFT_7:date"}, {}]}
        """);
    assertUpgraded(
        """
        {"$schema": "http://json-schema.org/draft-04/schema#",
         "allOf": [{"format": "date"}, {"format": "uri"}]}
        """,
        """
        {"allOf": [{}, {"x-format": "DRAFT_4:uri"}]}
        """);
  }

  @Test
  void convertsNumbersLikeOrgJson() {
    JsonNode upgraded =
        upgrade(
            """
            {"minimum": 9223372036854775807, "maximum": 9223372036854775808, "multipleOf": -2,
             "enum": [1, 1.0, 99999999999999999999]}
            """);

    assertThat(upgraded.get("minimum").longValue()).isEqualTo(Long.MAX_VALUE);
    assertThat(upgraded.get("maximum").isDouble()).isTrue();
    assertThat(upgraded.get("multipleOf").intValue()).isEqualTo(2);
    assertThat(upgraded.get("enum").get(0).isInt()).isTrue();
    assertThat(upgraded.get("enum").get(1).isDouble()).isTrue();
    assertThat(upgraded.get("enum").get(2).isDouble()).isTrue();
  }

  @Test
  void keepsScalarLiterals() {
    assertUpgraded(
        "{\"enum\": [1, \"a\", null], \"const\": 1.0}",
        "{\"enum\": [1, \"a\", null], \"const\": 1.0}");
    assertUpgraded("{\"enum\": []}", "{\"enum\": []}");
  }

  /** null in the schema also matches a missing key */
  @Test
  void describesObjectsAndArraysOfEnum() {
    assertUpgraded(
        """
        {"type": "object", "allOf": [{"title": "a"}], "enum": ["x", {"a": 1, "b": null}, [1.0]]}
        """,
        """
        {"type": "object",
         "allOf": [{}, {"anyOf": [
           {"type": "object", "minProperties": 2, "maxProperties": 2, "required": ["a"],
            "properties": {"a": {"type": "integer", "const": 1}, "b": {"const": null}}},
           {"type": "array", "minItems": 1, "maxItems": 1,
            "prefixItems": [{"not": {"type": "integer"}, "const": 1.0}]},
           {"enum": ["x"]}]}]}
        """);
  }

  /** null in the fact also matches a missing key */
  @Test
  void describesObjectOfConst() {
    assertUpgraded(
        """
        {"const": {"a": "x", "b": []}}
        """,
        """
        {"allOf": [
          {"type": "object", "minProperties": 2, "maxProperties": 2,
           "properties": {"a": {"const": "x"}, "b": {"type": "array", "minItems": 0, "maxItems": 0}},
           "additionalProperties": {"type": "null"}}]}
        """);
  }

  @Test
  void removesNegativeLimits() {
    assertUpgraded(
        "{\"minLength\": -1, \"maxItems\": -1, \"minProperties\": 2, \"maxProperties\": -1}",
        """
        {"minItems": 1, "maxItems": 0, "minProperties": 2, "maxProperties": 0}
        """);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"type\": \"text\"}",
        "{\"type\": [\"string\", 1]}",
        "{\"title\": 1}",
        "{\"maxLength\": \"3\"}",
        "{\"minItems\": 1.0}",
        "{\"required\": true}",
        "{\"required\": [1]}",
        "{\"properties\": []}",
        "{\"properties\": {\"a\": \"string\"}}",
        "{\"dependencies\": {\"a\": \"b\"}}",
        "{\"exclusiveMinimum\": true}",
        "{\"multipleOf\": 0}",
        "{\"$ref\": 1}",
        "{\"$ref\": \"#/definitions/a\"}",
        "{\"$schema\": 1}",
        "{\"enum\": [{\"$id\": \"http://[\"}]}",
        "{\"enum\": [[1e400]]}"
      })
  void failsIfMalformed(String schema) {
    assertThatThrownBy(() -> upgrade(schema)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void pointsToMalformedKeyword() {
    assertThatThrownBy(() -> upgrade("{\"properties\": {\"a\": {\"maxLength\": \"3\"}}}"))
        .hasMessage("#/properties/a/maxLength must be an integer, but is \"3\"");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "{", "[]", "true", "{\"$ref\": \"http://localhost:1/a.json\"}"})
  void failsIfNotReadable(String schema) {
    assertThatThrownBy(() -> upgrade(schema)).isInstanceOf(IOException.class);
  }
}
