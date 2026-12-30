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
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.stream.IntStream;

/**
 * Generates any number of different schemas that look like those of a typical schema registry,
 * together with valid facts. The same seed always leads to the same schema.
 */
final class SchemaGenerator {

  record Generated(String schema, List<String> validFacts) {}

  private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
  private static final int FACTS_PER_SCHEMA = 3;
  private static final int MAX_DEPTH = 3;
  private static final List<String> WORDS =
      List.of(
          "account",
          "address",
          "amount",
          "booking",
          "capacity",
          "category",
          "channel",
          "city",
          "code",
          "comment",
          "contract",
          "country",
          "created",
          "currency",
          "customer",
          "date",
          "description",
          "direction",
          "email",
          "end",
          "exit",
          "flag",
          "gas",
          "group",
          "hub",
          "id",
          "item",
          "kind",
          "language",
          "limit",
          "market",
          "name",
          "network",
          "number",
          "offer",
          "operator",
          "order",
          "party",
          "period",
          "phone",
          "point",
          "price",
          "product",
          "quantity",
          "reason",
          "reference",
          "region",
          "role",
          "shipper",
          "source",
          "start",
          "state",
          "status",
          "street",
          "system",
          "target",
          "tariff",
          "time",
          "title",
          "type",
          "unit",
          "user",
          "value",
          "version",
          "volume",
          "zone");

  private final Random random;
  private final ObjectNode definitions = JSON.objectNode();
  private final List<ObjectNode> definitionSchemas = new ArrayList<>();

  private SchemaGenerator(long seed) {
    random = new Random(seed);
  }

  static List<Generated> generate(int count) {
    return IntStream.range(0, count).parallel().mapToObj(SchemaGenerator::forSeed).toList();
  }

  static Generated forSeed(long seed) {
    return new SchemaGenerator(seed).run(seed);
  }

  private Generated run(long seed) {
    int numberOfDefinitions = random.nextInt(4);
    for (int i = 0; i < numberOfDefinitions; i++) {
      ObjectNode definition = objectSchema(2, 3 + random.nextInt(5));
      definitions.set("def" + i, definition);
      definitionSchemas.add(definition);
    }

    ObjectNode schema = JSON.objectNode();
    if (seed % 10 == 0) {
      schema.put("$schema", "http://json-schema.org/draft-04/schema#");
    } else if (seed % 2 == 0) {
      schema.put("$schema", "http://json-schema.org/draft-07/schema#");
    }
    schema.put("title", "Generated" + seed);
    schema.setAll(objectSchema(0, 5 + random.nextInt(31)));
    if (!definitions.isEmpty()) {
      schema.set("definitions", definitions);
    }

    List<String> facts = new ArrayList<>();
    for (int i = 0; i < FACTS_PER_SCHEMA; i++) {
      facts.add(value(schema).toString());
    }
    return new Generated(schema.toString(), facts);
  }

  private ObjectNode objectSchema(int depth, int numberOfProperties) {
    ObjectNode schema = JSON.objectNode();
    schema.put("type", "object");
    ObjectNode properties = schema.putObject("properties");
    while (properties.size() < numberOfProperties) {
      properties.set(name(), propertySchema(depth));
    }
    ArrayNode required = JSON.arrayNode();
    properties
        .fieldNames()
        .forEachRemaining(
            name -> {
              if (random.nextInt(100) < 60) {
                required.add(name);
              }
            });
    if (!required.isEmpty()) {
      schema.set("required", required);
    }
    int additionalProperties = random.nextInt(100);
    if (additionalProperties < 70) {
      schema.put("additionalProperties", additionalProperties >= 50);
    }
    return schema;
  }

  private String name() {
    String second = word();
    return word() + Character.toUpperCase(second.charAt(0)) + second.substring(1);
  }

  private String word() {
    return WORDS.get(random.nextInt(WORDS.size()));
  }

  private ObjectNode propertySchema(int depth) {
    ObjectNode schema = JSON.objectNode();
    int kind = random.nextInt(100);
    if (kind < 25) {
      schema.put("type", "string");
      if (random.nextBoolean()) {
        schema.put("minLength", 1).put("maxLength", 40 + random.nextInt(200));
      }
    } else if (kind < 35) {
      schema.put("type", "string").put("format", "uuid");
      schema.put("pattern", "^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$");
    } else if (kind < 45) {
      schema.put("type", "string");
      schema.put("format", List.of("date-time", "date", "email").get(random.nextInt(3)));
    } else if (kind < 55) {
      ArrayNode values = schema.put("type", "string").putArray("enum");
      int size = 2 + random.nextInt(8);
      for (int i = 0; i < size; i++) {
        values.add(word().toUpperCase() + "_" + i);
      }
    } else if (kind < 65) {
      schema.put("type", "integer").put("minimum", random.nextInt(10));
    } else if (kind < 70) {
      schema.put("type", "number");
    } else if (kind < 75) {
      schema.put("type", "boolean");
    } else if (kind < 80) {
      schema.putArray("type").add("string").add("null");
    } else if (kind < 88 && depth < MAX_DEPTH) {
      schema.put("type", "array").put("minItems", 1);
      schema.set("items", propertySchema(depth + 1));
    } else if (kind < 94 && depth == 0 && !definitions.isEmpty()) {
      schema.put("$ref", "#/definitions/def" + random.nextInt(definitions.size()));
    } else if (depth < MAX_DEPTH) {
      return objectSchema(depth + 1, 2 + random.nextInt(6));
    } else {
      schema.put("type", "string");
    }
    return schema;
  }

  private JsonNode value(ObjectNode schema) {
    if (schema.has("$ref")) {
      String ref = schema.get("$ref").textValue();
      return value(definitionSchemas.get(ref.charAt(ref.length() - 1) - '0'));
    }
    if (schema.has("enum")) {
      return schema.get("enum").get(random.nextInt(schema.get("enum").size()));
    }
    JsonNode type = schema.get("type");
    if (type.isArray()) {
      return random.nextInt(4) == 0 ? JSON.nullNode() : JSON.textNode(word());
    }
    return switch (type.textValue()) {
      case "object" -> object(schema);
      case "array" -> {
        ArrayNode array = JSON.arrayNode();
        int size = 1 + random.nextInt(3);
        for (int i = 0; i < size; i++) {
          array.add(value((ObjectNode) schema.get("items")));
        }
        yield array;
      }
      case "integer" -> JSON.numberNode(schema.path("minimum").intValue() + random.nextInt(1000));
      case "number" -> JSON.numberNode(random.nextInt(100_000) / 100.0);
      case "boolean" -> JSON.booleanNode(random.nextBoolean());
      default -> JSON.textNode(string(schema));
    };
  }

  private ObjectNode object(ObjectNode schema) {
    ObjectNode result = JSON.objectNode();
    List<String> required = new ArrayList<>();
    schema.path("required").forEach(name -> required.add(name.textValue()));
    schema
        .get("properties")
        .fields()
        .forEachRemaining(
            property -> {
              if (required.contains(property.getKey()) || random.nextInt(100) < 70) {
                result.set(property.getKey(), value((ObjectNode) property.getValue()));
              }
            });
    return result;
  }

  private String string(ObjectNode schema) {
    return switch (schema.path("format").asText()) {
      case "uuid" -> new UUID(random.nextLong(), random.nextLong()).toString();
      case "date-time" -> date() + "T%02d:15:30Z".formatted(random.nextInt(24));
      case "date" -> date();
      case "email" -> word() + "@example.com";
      default -> word() + " " + word();
    };
  }

  private String date() {
    return "20%02d-%02d-%02d"
        .formatted(10 + random.nextInt(17), 1 + random.nextInt(12), 1 + random.nextInt(28));
  }
}
