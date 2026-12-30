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

import lombok.NonNull;

/**
 * Creates {@link JsonSchema}s. This is the only place where a JSON Schema library is plugged in: an
 * implementation must not leak types of the library it uses, and is only to be referenced by {@link
 * JsonSchemaEngines}.
 *
 * <p>Which facts are valid must not depend on the engine. The reference is what everit-json-schema
 * 1.14.6 does with draft-07 support, in particular:
 *
 * <ul>
 *   <li>Schemas are draft-07, unless "$schema" declares draft-04 or draft-06.
 *   <li>1.0 is a number, but not an integer.
 *   <li>Integers beyond the range of a long are floating point numbers, and not integers.
 *   <li>If a key occurs more than once in an object, the last one wins.
 * </ul>
 *
 * <p>Only the texts of the error messages are specific to the engine.
 */
public interface JsonSchemaEngine {

  /**
   * @throws IllegalArgumentException if the schema cannot be parsed or loaded
   */
  JsonSchema compile(@NonNull String schemaJson);
}
