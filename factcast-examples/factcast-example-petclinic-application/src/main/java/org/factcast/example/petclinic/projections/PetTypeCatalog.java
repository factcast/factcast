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
package org.factcast.example.petclinic.projections;

import java.util.*;
import org.factcast.example.petclinic.events.*;
import org.factcast.factus.Handler;
import org.factcast.factus.projection.SnapshotProjection;
import org.factcast.factus.serializer.ProjectionMetaData;

@ProjectionMetaData(revisionId = "2")
public final class PetTypeCatalog implements SnapshotProjection {
  private final Map<UUID, String> entries = new LinkedHashMap<>();

  private PetTypeCatalog() {}

  public boolean contains(String name) {
    return entries.containsValue(name);
  }

  public Map<UUID, String> all() {
    return Map.copyOf(entries);
  }

  public List<String> names() {
    return entries.values().stream().sorted().toList();
  }

  @Handler
  private void apply(PetTypeAddedV1 e) {
    entries.put(e.petTypeId(), e.name());
  }

  @Handler
  private void apply(PetTypeRenamedV1 e) {
    entries.put(e.petTypeId(), e.name());
  }

  @Handler
  private void apply(PetTypeDeletedV1 e) {
    entries.remove(e.petTypeId());
  }
}
