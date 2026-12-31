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
package org.factcast.example.petclinic.events;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import lombok.Builder;
import lombok.NonNull;
import org.factcast.factus.event.EventObject;
import org.factcast.factus.event.Specification;

@Specification(ns = "petclinic", type = "VetDetailsChanged", version = 1)
@Builder
public record VetDetailsChangedV1(
    @NonNull UUID vetId,
    @NonNull String firstName,
    @NonNull String lastName,
    @NonNull Set<UUID> specialtyIds)
    implements EventObject {
  public VetDetailsChangedV1 {
    specialtyIds = Set.copyOf(specialtyIds);
  }

  @Override
  public Set<UUID> aggregateIds() {
    var ids = new HashSet<>(specialtyIds);
    ids.add(vetId);
    return Set.copyOf(ids);
  }
}
