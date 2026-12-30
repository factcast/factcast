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

import java.util.List;
import lombok.NonNull;

/**
 * A JSON Schema that is ready for validating facts. Implementations are immutable and thread-safe.
 *
 * @see JsonSchemaEngine
 */
public interface JsonSchema {

  /**
   * @param jsonObject the JSON object to validate
   * @return the error messages (each starting with the JSON pointer of the invalid value, like
   *     "#/person/age: ..."), empty if the object is valid
   * @throws UnparseableJsonException if the given string is not a JSON object
   */
  List<String> validate(@NonNull String jsonObject);

  /** thrown if the JSON to be validated cannot be parsed */
  class UnparseableJsonException extends IllegalArgumentException {
    public UnparseableJsonException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
