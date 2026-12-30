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
import java.util.List;
import java.util.stream.Stream;
import lombok.NonNull;

/**
 * The JSON Schema drafts everit-json-schema distinguishes. Schemas declaring anything else (or
 * nothing) in "$schema" are treated as draft-07, because factcast configures everit with
 * draftV7Support().
 */
public enum LegacyDraft {
  DRAFT_4(
      List.of(
          "http://json-schema.org/draft-04/schema",
          "https://json-schema.org/draft-04/schema",
          "http://json-schema.org/schema",
          "https://json-schema.org/schema")),
  DRAFT_6(
      List.of("http://json-schema.org/draft-06/schema", "https://json-schema.org/draft-06/schema")),
  DRAFT_7(
      List.of("http://json-schema.org/draft-07/schema", "https://json-schema.org/draft-07/schema"));

  private final List<String> metaSchemaUrlPrefixes;

  LegacyDraft(List<String> metaSchemaUrlPrefixes) {
    this.metaSchemaUrlPrefixes = metaSchemaUrlPrefixes;
  }

  /** the keyword that declares the identifier of a schema */
  String idKeyword() {
    return this == DRAFT_4 ? "id" : "$id";
  }

  boolean isAtLeast(LegacyDraft other) {
    return compareTo(other) >= 0;
  }

  /**
   * @param fallback used if the draft is not declared, or not known to everit
   */
  static LegacyDraft detect(@NonNull JsonNode schema, @NonNull LegacyDraft fallback) {
    JsonNode metaSchema = schema.get("$schema");
    if (metaSchema == null) {
      return fallback;
    }
    if (!metaSchema.isTextual()) {
      throw new IllegalArgumentException("$schema must be a string, but is " + metaSchema);
    }
    return Stream.of(values())
        .filter(d -> d.metaSchemaUrlPrefixes.stream().anyMatch(metaSchema.textValue()::startsWith))
        .findFirst()
        .orElse(fallback);
  }
}
