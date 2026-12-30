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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import lombok.NonNull;
import org.factcast.store.registry.validation.jsonschema.JsonSchema;
import org.factcast.store.registry.validation.jsonschema.JsonSchemaEngine;
import org.factcast.store.registry.validation.jsonschema.upgrade.LegacyFormat;
import org.factcast.store.registry.validation.jsonschema.upgrade.SchemaUpgrader;
import org.sjf4j.schema.PlanningOptions;
import org.sjf4j.schema.SchemaDialect;
import org.sjf4j.schema.SchemaPlan;
import org.sjf4j.schema.SchemaRegistry;

/**
 * Validates with sjf4j, which does not know draft-04 and draft-06, and interprets draft-07
 * differently than everit in some details. So it only gets to see schemas that have been upgraded
 * to draft 2020-12.
 */
public final class Sjf4jJsonSchemaEngine implements JsonSchemaEngine {

  private static final ObjectMapper OM = new ObjectMapper();

  /** required by sjf4j, but of no relevance as upgraded schemas are self-contained */
  private static final URI SCHEMA_URI = URI.create("factcast:/schema");

  private static final String PATTERN = "pattern";

  private static final PlanningOptions OPTIONS =
      PlanningOptions.builder().regexEngine(new FormatRegexEngine()).build();

  @Override
  public JsonSchema compile(@NonNull String schemaJson) {
    try {
      ObjectNode upgraded = SchemaUpgrader.upgrade(schemaJson, Sjf4jJsonSchemaEngine::writeFormat);
      SchemaPlan plan =
          new SchemaRegistry(SchemaDialect.DRAFT_2020_12, OPTIONS)
              .register(
                  SCHEMA_URI,
                  org.sjf4j.schema.JsonSchema.fromNode(OM.convertValue(upgraded, Object.class)));
      return new Sjf4jJsonSchema(plan);
    } catch (Exception e) {
      throw new IllegalArgumentException("Cannot create schema from: \n " + schemaJson, e);
    }
  }

  /** sjf4j has no way to define formats, but it can be told how to evaluate a "pattern". */
  private static void writeFormat(ObjectNode schema, LegacyFormat format) {
    String pattern = FormatRegexEngine.patternFor(format);
    if (schema.has(PATTERN)) {
      schema.withArray("allOf").addObject().put(PATTERN, pattern);
    } else {
      schema.put(PATTERN, pattern);
    }
  }
}
