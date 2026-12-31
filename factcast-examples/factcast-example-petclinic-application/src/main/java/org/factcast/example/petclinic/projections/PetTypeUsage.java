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

// Catalog changes must check the locked stream even when the live pet index is still catching up.
@ProjectionMetaData(revisionId = "1")
public final class PetTypeUsage implements SnapshotProjection {
  private final Map<UUID, String> typeByPet = new HashMap<>();

  private PetTypeUsage() {}

  public List<UUID> petsOfType(String type) {
    return typeByPet.entrySet().stream()
        .filter(entry -> entry.getValue().equals(type))
        .map(Map.Entry::getKey)
        .toList();
  }

  @Handler
  private void apply(PetRegisteredV1 e) {
    typeByPet.put(e.petId(), e.petType());
  }

  @Handler
  private void apply(PetDetailsChangedV1 e) {
    typeByPet.put(e.petId(), e.petType());
  }

  @Handler
  private void apply(PetDeletedV1 e) {
    typeByPet.remove(e.petId());
  }
}
