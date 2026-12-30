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
import java.util.HashMap;
import java.util.Map;
import lombok.NonNull;

/**
 * Defines how a schema is to be interpreted.
 *
 * @param formats the known formats by name. Not necessarily those of the draft, if documents with
 *     different drafts refer to each other.
 */
record Dialect(@NonNull LegacyDraft draft, @NonNull Map<String, LegacyFormat> formats) {

  static Dialect of(@NonNull LegacyDraft draft) {
    return new Dialect(draft, LegacyFormat.forDraft(draft));
  }

  /**
   * @return the dialect of a schema that is referenced by a schema with this dialect, and is part
   *     of another document. The formats are those everit knows then: not the ones of the draft the
   *     other document declares, but only those of the documents that led to it.
   */
  Dialect forReferenceTo(@NonNull JsonNode otherDocument) {
    Map<String, LegacyFormat> merged = new HashMap<>(formats);
    merged.putAll(LegacyFormat.forDraft(draft));
    return new Dialect(LegacyDraft.detect(otherDocument, draft), Map.copyOf(merged));
  }
}
