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

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import lombok.NonNull;
import org.factcast.store.registry.validation.jsonschema.JsonSchema;
import org.factcast.store.registry.validation.jsonschema.UnparseableJsonException;
import org.sjf4j.schema.SchemaPlan;
import org.sjf4j.schema.ValidationResult;

record Sjf4jJsonSchema(@NonNull SchemaPlan plan) implements JsonSchema {

  @Override
  public List<String> validate(@NonNull String jsonObject) {
    Map<String, Object> fact = parse(jsonObject);
    // almost all facts are valid, and this is faster than collecting errors
    if (plan.isValid(fact, false)) {
      return Collections.emptyList();
    }
    List<String> errors =
        plan.validate(fact, false, false).getErrors().stream()
            .map(Sjf4jJsonSchema::format)
            .distinct()
            .toList();
    // an invalid fact must never be reported as valid
    return errors.isEmpty() ? List.of("#: does not match the schema") : errors;
  }

  private static Map<String, Object> parse(String jsonObject) {
    try {
      return FactReader.read(jsonObject);
    } catch (IOException e) {
      throw new UnparseableJsonException(e.getMessage(), e);
    }
  }

  private static String format(ValidationResult.Detail error) {
    String message =
        switch (error.getKeyword()) {
            // like a property that is not known, while additionalProperties is false
          case "false" -> "is not allowed";
            // the prefix stands for a Java array
          case "enum" ->
              error.getMessage().replaceFirst("^expected one of A\\[", "expected one of [");
          default -> FormatRegexEngine.replacePatternByFormat(error.getMessage());
        };
    return "#" + error.getInstancePs().rootedPointerExpr() + ": " + message;
  }
}
