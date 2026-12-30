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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.util.RawValue;
import java.util.ArrayList;
import java.util.List;
import lombok.SneakyThrows;
import lombok.experimental.UtilityClass;

/**
 * Creates variants of a JSON document, each with a single modification. Every value of the document
 * is removed, replaced by each of {@link #VALUES}, and extended (if it is an array or an object).
 */
@UtilityClass
class JsonMutations {

  /** JSON values that are likely to be treated differently by different libraries */
  static final List<String> VALUES =
      List.of(
          "null",
          "true",
          "false",
          "\"\"",
          "\"x\"",
          "\"2026-09-16\"",
          "\"2026-09-16T10:15:30Z\"",
          "\"a@example.com\"",
          "\"1.2.3.4\"",
          "\"\uD83D\uDE00\uD83D\uDE00\"",
          "0",
          "-0",
          "-0.0",
          "1",
          "-1",
          "1.0",
          "1.5",
          "0.1",
          "1e10",
          "1e400",
          "9223372036854775807",
          "9223372036854775808",
          "99999999999999999999",
          "[]",
          "[1, 1]",
          "[1, 1.0]",
          "[\"x\", null]",
          "{}",
          "{\"a\": 1}");

  private static final ObjectMapper OM = new ObjectMapper();

  static List<String> of(String json) {
    return of(json, VALUES);
  }

  @SneakyThrows
  static List<String> of(String json, List<String> values) {
    JsonNode root = OM.readTree(json);
    List<String> result = new ArrayList<>();
    mutateChildren(root, root, values, result);
    return result;
  }

  /** Adds a property to each object of the document (or replaces it). */
  @SneakyThrows
  static List<String> withProperty(String json, String name, List<String> values) {
    JsonNode root = OM.readTree(json);
    List<String> result = new ArrayList<>();
    List<JsonNode> pending = new ArrayList<>(List.of(root));
    while (!pending.isEmpty()) {
      JsonNode node = pending.remove(pending.size() - 1);
      node.forEach(pending::add);
      if (node instanceof ObjectNode object) {
        JsonNode original = object.get(name);
        for (String value : values) {
          object.put(name, value);
          result.add(root.toString());
        }
        object.remove(name);
        if (original != null) {
          object.set(name, original);
        }
      }
    }
    return result;
  }

  private static void mutateChildren(
      JsonNode root, JsonNode node, List<String> values, List<String> result) {
    if (node instanceof ObjectNode object) {
      List<String> names = new ArrayList<>();
      object.fieldNames().forEachRemaining(names::add);
      for (String name : names) {
        JsonNode value = object.get(name);
        for (String replacement : values) {
          object.putRawValue(name, new RawValue(replacement));
          result.add(root.toString());
        }
        object.set(name, value);
        mutateChildren(root, value, values, result);

        ObjectNode backup = object.objectNode();
        backup.setAll(object);
        object.remove(name);
        result.add(root.toString());
        object.removeAll();
        object.setAll(backup);
      }
      object.put("anUnknownProperty", 1);
      result.add(root.toString());
      object.remove("anUnknownProperty");
    } else if (node instanceof ArrayNode array) {
      for (int i = 0; i < array.size(); i++) {
        JsonNode value = array.get(i);
        for (String replacement : values) {
          array.setRawValue(i, new RawValue(replacement));
          result.add(root.toString());
        }
        array.set(i, value);
        mutateChildren(root, value, values, result);
      }
      for (String additional : values) {
        array.addRawValue(new RawValue(additional));
        result.add(root.toString());
        array.remove(array.size() - 1);
      }
    }
  }
}
