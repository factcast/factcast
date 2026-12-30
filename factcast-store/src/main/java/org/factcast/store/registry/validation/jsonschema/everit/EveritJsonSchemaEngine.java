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
package org.factcast.store.registry.validation.jsonschema.everit;

import java.util.Collections;
import java.util.List;
import lombok.NonNull;
import org.everit.json.schema.Schema;
import org.everit.json.schema.ValidationException;
import org.everit.json.schema.loader.SchemaLoader;
import org.factcast.store.registry.validation.jsonschema.JsonSchema;
import org.factcast.store.registry.validation.jsonschema.JsonSchemaEngine;
import org.factcast.store.registry.validation.jsonschema.UnparseableJsonException;
import org.json.JSONException;
import org.json.JSONObject;

/** Validates with everit-json-schema. */
public final class EveritJsonSchemaEngine implements JsonSchemaEngine {

  @Override
  public JsonSchema compile(@NonNull String schemaJson) {
    try {
      SchemaLoader loader =
          SchemaLoader.builder().draftV7Support().schemaJson(new JSONObject(schemaJson)).build();
      return new EveritJsonSchema(loader.load().build());
    } catch (Exception e) {
      throw new IllegalArgumentException("Cannot create schema from: \n " + schemaJson, e);
    }
  }

  private record EveritJsonSchema(Schema schema) implements JsonSchema {

    @Override
    public List<String> validate(@NonNull String jsonObject) {
      try {
        schema.validate(new JSONObject(jsonObject));
        return Collections.emptyList();
      } catch (ValidationException e) {
        return e.getAllMessages();
      } catch (JSONException e) {
        // some errors, like [1,,2], are only found when accessing the value
        throw new UnparseableJsonException(e.getMessage(), e);
      }
    }
  }
}
