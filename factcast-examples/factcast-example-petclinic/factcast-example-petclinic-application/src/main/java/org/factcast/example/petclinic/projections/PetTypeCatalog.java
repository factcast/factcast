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

import jakarta.annotation.PostConstruct;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.factcast.example.petclinic.events.*;
import org.factcast.factus.Handler;
import org.factcast.factus.ProjectionAccessor;
import org.factcast.factus.projection.LocalManagedProjection;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class PetTypeCatalog extends LocalManagedProjection {
  private final ProjectionAccessor projections;
  private final Map<UUID, String> entries = new HashMap<>();
  private volatile Map<UUID, String> catalog = Map.of();

  @PostConstruct
  @Scheduled(
      initialDelayString = "${petclinic.pet-type-catalog.refresh-delay}",
      fixedDelayString = "${petclinic.pet-type-catalog.refresh-delay}")
  private void refresh() {
    projections.update(this);
  }

  @Override
  public void onComplete() {
    // Readers keep the previous catalog until the scheduled update has applied the whole batch.
    catalog = Map.copyOf(entries);
  }

  public Map<UUID, String> all() {
    return catalog;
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
