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

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import lombok.NonNull;

/** A file with a schema, in which other schemas can be found by identifier or JSON pointer. */
final class SchemaDocument {

  /** org.json tolerates these as well */
  private static final ObjectMapper OM =
      JsonMapper.builder()
          .enable(
              JsonReadFeature.ALLOW_JAVA_COMMENTS,
              JsonReadFeature.ALLOW_YAML_COMMENTS,
              JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS,
              JsonReadFeature.ALLOW_BACKSLASH_ESCAPING_ANY_CHARACTER)
          .build();

  private static final String BYTE_ORDER_MARK = "\uFEFF";

  private final SchemaLocation root;

  /** schemas by "$id", created on demand */
  private Map<String, SchemaLocation> byId;

  private SchemaDocument(JsonNode json, Dialect dialect, URI uri) throws IOException {
    if (!json.isObject()) {
      throw new IOException("Expected a JSON object, but found " + json.getNodeType());
    }
    this.root = new SchemaLocation(json, this, dialect, "#", uri);
  }

  static SchemaDocument parse(@NonNull String json) throws IOException {
    JsonNode node = OM.readTree(json.startsWith(BYTE_ORDER_MARK) ? json.substring(1) : json);
    LegacyDraft draft = LegacyDraft.detect(node, LegacyDraft.DRAFT_7);
    return new SchemaDocument(node, Dialect.of(draft), null);
  }

  /**
   * @param dialect the one of the referring schema. This is what everit uses to find schemas within
   *     another document, no matter which draft it declares.
   */
  static SchemaDocument load(@NonNull URI uri, @NonNull Dialect dialect) throws IOException {
    try (InputStream in = RemoteDocuments.open(uri)) {
      return new SchemaDocument(OM.readTree(in), dialect, uri);
    }
  }

  SchemaLocation root() {
    return root;
  }

  /**
   * @param id exactly as declared in the document
   * @return null if there is no such schema
   */
  SchemaLocation findById(@NonNull String id) {
    if (byId == null) {
      byId = new HashMap<>();
      collectIds(root);
    }
    return byId.get(id);
  }

  private void collectIds(SchemaLocation location) {
    JsonNode id = location.node().get(location.draft().idKeyword());
    if (id != null && id.isTextual()) {
      byId.put(id.textValue(), location);
    }
    if (location.node().isObject()) {
      location.names().forEach(name -> collectIds(location.child(name)));
    } else {
      for (int i = 0; i < location.node().size(); i++) {
        collectIds(location.child(i));
      }
    }
  }

  /**
   * @param fragment including the leading '#', either an identifier or a JSON pointer
   */
  SchemaLocation find(@NonNull String fragment) {
    SchemaLocation result = findById(fragment);
    if (result != null) {
      return result;
    }
    result = root;
    String[] segments = fragment.split("/");
    for (int i = 1; i < segments.length; i++) {
      result = result.child(unescape(segments[i]));
    }
    return result;
  }

  private static String unescape(String segment) {
    return URLDecoder.decode(segment, StandardCharsets.UTF_8)
        .replace("~1", "/")
        .replace("~0", "~")
        .replace("\\\"", "\"")
        .replace("\\\\", "\\");
  }
}
