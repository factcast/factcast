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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.DoubleNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

/**
 * Creates schemas that accept exactly what everit considers to be equal to a value of "enum" or
 * "const".
 *
 * <p>Within arrays and objects, everit compares with equals(), so 1 and 1.0 are not the same. Two
 * objects of the same size are also the same if one of them has null where the other one lacks the
 * key. This works in one direction only, which is not the same for "enum" and "const".
 *
 * <p>Known difference: everit distinguishes 0.0 from -0.0, but the schemas do not.
 */
@UtilityClass
class LiteralSchemas {

  private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

  private enum Direction {
    /** null within the literal is the same as a missing key of the value */
    ENUM,
    /** null within the value is the same as a missing key of the literal */
    CONST
  }

  static ObjectNode forEnum(@NonNull ArrayNode literals) {
    ArrayNode scalars = JSON.arrayNode();
    ArrayNode alternatives = JSON.arrayNode();
    for (JsonNode literal : literals) {
      if (literal.isContainerNode()) {
        alternatives.add(container(literal, Direction.ENUM));
      } else {
        scalars.add(scalar(literal));
      }
    }
    if (alternatives.isEmpty()) {
      return JSON.objectNode().set("enum", scalars);
    }
    if (!scalars.isEmpty()) {
      alternatives.addObject().set("enum", scalars);
    }
    return alternatives.size() == 1
        ? (ObjectNode) alternatives.get(0)
        : JSON.objectNode().set("anyOf", alternatives);
  }

  static ObjectNode forConst(@NonNull JsonNode literal) {
    return literal.isContainerNode()
        ? container(literal, Direction.CONST)
        : JSON.objectNode().set("const", scalar(literal));
  }

  /**
   * @return the number everit (that is, org.json) would have, or any other value as it is
   */
  static JsonNode scalar(@NonNull JsonNode node) {
    if (node.isNumber() && Double.isInfinite(node.doubleValue())) {
      throw new IllegalArgumentException("Number out of range: " + node);
    }
    return node.isBigInteger() ? DoubleNode.valueOf(node.doubleValue()) : node;
  }

  private static ObjectNode container(JsonNode literal, Direction direction) {
    return literal.isArray() ? array(literal, direction) : object(literal, direction);
  }

  private static ObjectNode array(JsonNode literal, Direction direction) {
    ObjectNode result = JSON.objectNode().put("type", "array");
    result.put("minItems", literal.size()).put("maxItems", literal.size());
    if (!literal.isEmpty()) {
      ArrayNode items = result.putArray("prefixItems");
      literal.forEach(item -> items.add(nested(item, direction)));
    }
    return result;
  }

  private static ObjectNode object(JsonNode literal, Direction direction) {
    ObjectNode result = JSON.objectNode().put("type", "object");
    result.put("minProperties", literal.size()).put("maxProperties", literal.size());
    ObjectNode properties = result.putObject("properties");
    ArrayNode required = JSON.arrayNode();
    literal
        .properties()
        .forEach(
            e -> {
              properties.set(e.getKey(), nested(e.getValue(), direction));
              if (!e.getValue().isNull()) {
                required.add(e.getKey());
              }
            });
    if (direction == Direction.ENUM) {
      result.set("required", required);
    } else {
      result.putObject("additionalProperties").put("type", "null");
    }
    return result;
  }

  private static ObjectNode nested(JsonNode literal, Direction direction) {
    if (literal.isContainerNode()) {
      return container(literal, direction);
    }
    JsonNode scalar = scalar(literal);
    ObjectNode result = JSON.objectNode();
    if (scalar.isIntegralNumber()) {
      result.put("type", "integer");
    } else if (scalar.isNumber()) {
      result.putObject("not").put("type", "integer");
    }
    return result.set("const", scalar);
  }
}
