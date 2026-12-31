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

@ProjectionMetaData(revisionId = "3")
public final class SpecialtyCatalog implements SnapshotProjection {
  private final Map<UUID, String> entries = new LinkedHashMap<>();
  // Deletion must account for assignments made since the directory's last scheduled update.
  private final Map<UUID, Set<UUID>> assignments = new HashMap<>();

  private SpecialtyCatalog() {}

  public boolean contains(String name) {
    return entries.containsValue(name);
  }

  public Map<UUID, String> all() {
    return Map.copyOf(entries);
  }

  public boolean inUse(UUID specialtyId) {
    return assignments.values().stream().anyMatch(ids -> ids.contains(specialtyId));
  }

  @Handler
  private void apply(SpecialtyAssignedToVetV1 e) {
    assignments.computeIfAbsent(e.vetId(), id -> new HashSet<>()).add(e.specialtyId());
  }

  @Handler
  private void apply(VetDetailsChangedV1 e) {
    assignments.put(e.vetId(), new HashSet<>(e.specialtyIds()));
  }

  @Handler
  private void apply(VetDeletedV1 e) {
    assignments.remove(e.vetId());
  }

  @Handler
  private void apply(SpecialtyAddedV1 e) {
    entries.put(e.specialtyId(), e.name());
  }

  @Handler
  private void apply(SpecialtyRenamedV1 e) {
    entries.put(e.specialtyId(), e.name());
  }

  @Handler
  private void apply(SpecialtyDeletedV1 e) {
    entries.remove(e.specialtyId());
  }
}
