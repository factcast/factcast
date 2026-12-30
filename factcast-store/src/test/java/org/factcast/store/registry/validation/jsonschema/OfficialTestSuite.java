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
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import lombok.SneakyThrows;
import lombok.experimental.UtilityClass;

/**
 * The official JSON Schema Test Suite for draft-04, draft-06 and draft-07.
 *
 * <p>Facts are always JSON objects, but most values in the suite are not. So every value is wrapped
 * into an object, and every schema is applied to {@value #PROPERTY} of that object.
 *
 * <p>Schemas that would have to be downloaded are left out, as the results must not depend on the
 * network.
 */
@UtilityClass
class OfficialTestSuite {

  private static final String PROPERTY = "value";

  private static final List<String> EXTERNAL_REFERENCES =
      List.of("\"$ref\":\"http://json-schema.org/", "\"$ref\":\"http://localhost:1234/nested.json");

  private static final ObjectMapper OM = new ObjectMapper();

  /** the way a draft has to be declared in order to be used by everit */
  private static final Map<String, String> META_SCHEMAS =
      Map.of(
          "draft4", "http://json-schema.org/draft-04/schema#",
          "draft6", "http://json-schema.org/draft-06/schema#",
          "draft7", "http://json-schema.org/draft-07/schema#");

  record Case(String name, String schema, String fact, boolean valid) {
    @Override
    public String toString() {
      return name;
    }
  }

  @SneakyThrows
  static List<Case> load() {
    Path root = Path.of(OfficialTestSuite.class.getResource("/json-schema-test-suite").toURI());
    List<Case> cases = new ArrayList<>();
    for (String draft : META_SCHEMAS.keySet().stream().sorted().toList()) {
      List<Path> files;
      try (Stream<Path> s = Files.walk(root.resolve(draft))) {
        files = s.filter(p -> p.toString().endsWith(".json")).sorted().toList();
      }
      for (Path file : files) {
        for (JsonNode group : OM.readTree(file.toFile())) {
          String schema = wrapSchema(group.get("schema"), draft);
          if (EXTERNAL_REFERENCES.stream().anyMatch(schema::contains)) {
            continue;
          }
          for (JsonNode test : group.get("tests")) {
            cases.add(
                new Case(
                    "%s | %s | %s"
                        .formatted(
                            root.relativize(file).toString().replace('\\', '/'),
                            group.get("description").textValue(),
                            test.get("description").textValue()),
                    schema,
                    wrapValue(test.get("data").toString()),
                    test.get("valid").booleanValue()));
          }
        }
      }
    }
    return cases;
  }

  static String wrapValue(String json) {
    return "{\"" + PROPERTY + "\": " + json + "}";
  }

  private static String wrapSchema(JsonNode schema, String draft) {
    ObjectNode wrapper = JsonNodeFactory.instance.objectNode();
    wrapper.put("$schema", META_SCHEMAS.get(draft));
    JsonNode wrapped = schema.deepCopy();
    if (!(schema.path("$id").isTextual() || schema.path("id").isTextual())) {
      relocateReferences(wrapped);
    }
    wrapper.putObject("properties").set(PROPERTY, wrapped);
    return wrapper.toString();
  }

  /** the root of the schema is not the root of the document anymore */
  private static void relocateReferences(JsonNode node) {
    if (node instanceof ObjectNode o
        && o.get("$ref") instanceof TextNode ref
        && (ref.textValue().equals("#") || ref.textValue().startsWith("#/"))) {
      o.put("$ref", "#/properties/" + PROPERTY + ref.textValue().substring(1));
    }
    node.forEach(OfficialTestSuite::relocateReferences);
  }
}
