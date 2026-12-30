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

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.experimental.UtilityClass;

/**
 * Reads JSON into Maps and Lists, with everit's (that is org.json's) understanding of numbers. See
 * {@link DecimalInteger}.
 */
@UtilityClass
class FactReader {

  /** with the default size of the stack, this is about where everit overflows it */
  private static final int MAX_DEPTH = 2_000;

  /** The JSON is in memory already, so there is no reason to limit the size of its parts. */
  private static final JsonFactory FACTORY =
      JsonFactory.builder()
          .streamReadConstraints(
              StreamReadConstraints.builder()
                  .maxNestingDepth(MAX_DEPTH)
                  .maxNumberLength(Integer.MAX_VALUE)
                  .maxNameLength(Integer.MAX_VALUE)
                  .maxStringLength(Integer.MAX_VALUE)
                  .build())
          .build();

  /**
   * @throws IOException if the text is not exactly one JSON object
   */
  static Map<String, Object> read(String json) throws IOException {
    try (JsonParser p = FACTORY.createParser(json)) {
      if (p.nextToken() != JsonToken.START_OBJECT) {
        throw new IOException("Expected a JSON object");
      }
      Map<String, Object> result = readObject(p);
      if (p.nextToken() != null) {
        throw new IOException("Unexpected content after the JSON object");
      }
      return result;
    }
  }

  private static Map<String, Object> readObject(JsonParser p) throws IOException {
    Map<String, Object> result = new LinkedHashMap<>();
    for (String key = p.nextFieldName(); key != null; key = p.nextFieldName()) {
      Object value = readValue(p, p.nextToken());
      // org.json accepts numbers beyond the range of a double only within arrays
      if (value instanceof DecimalInteger d && d.isInfinite()) {
        throw new IOException("Number out of range for " + key);
      }
      // the last one wins, if a key occurs more than once
      result.put(key, value);
    }
    return result;
  }

  private static List<Object> readArray(JsonParser p) throws IOException {
    List<Object> result = new ArrayList<>();
    for (JsonToken t = p.nextToken(); t != JsonToken.END_ARRAY; t = p.nextToken()) {
      result.add(readValue(p, t));
    }
    return result;
  }

  private static Object readValue(JsonParser p, JsonToken token) throws IOException {
    return switch (token) {
      case START_OBJECT -> readObject(p);
      case START_ARRAY -> readArray(p);
      case VALUE_STRING -> p.getText();
      case VALUE_NUMBER_INT ->
          p.getNumberType() == JsonParser.NumberType.BIG_INTEGER
              ? toDecimal(p.getDoubleValue())
              : p.getNumberValue();
      case VALUE_NUMBER_FLOAT -> toDecimal(p.getDoubleValue());
      case VALUE_TRUE -> Boolean.TRUE;
      case VALUE_FALSE -> Boolean.FALSE;
      case VALUE_NULL -> null;
      default -> throw new IOException("Unexpected " + token);
    };
  }

  private static Number toDecimal(double value) {
    return value == Math.rint(value) ? new DecimalInteger(value) : (Number) value;
  }
}
