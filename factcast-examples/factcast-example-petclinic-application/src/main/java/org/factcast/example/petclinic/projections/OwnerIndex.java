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

import static java.util.Comparator.comparing;

import java.util.*;
import org.factcast.example.petclinic.domain.OwnerDetails;
import org.factcast.example.petclinic.events.*;
import org.factcast.example.petclinic.service.views.OwnerView;
import org.factcast.factus.Handler;
import org.factcast.factus.projection.SnapshotProjection;
import org.factcast.factus.serializer.ProjectionMetaData;

@ProjectionMetaData(revisionId = "2")
public final class OwnerIndex implements SnapshotProjection {
  private OwnerIndex() {}

  private final Map<UUID, OwnerDetails> owners = new HashMap<>();

  public List<OwnerView> matching(String prefix, PetIndex pets) {
    String start = prefix == null ? "" : prefix.strip().toLowerCase(Locale.ROOT);
    var byOwner = pets.byOwner();
    return owners.entrySet().stream()
        .filter(entry -> entry.getValue().lastName().toLowerCase(Locale.ROOT).startsWith(start))
        .sorted(
            Map.Entry.comparingByValue(
                comparing(OwnerDetails::lastName).thenComparing(OwnerDetails::firstName)))
        .map(
            entry ->
                new OwnerView(
                    entry.getKey(),
                    entry.getValue(),
                    byOwner.getOrDefault(entry.getKey(), List.of())))
        .toList();
  }

  public Optional<OwnerView> find(UUID id, PetIndex pets) {
    return Optional.ofNullable(owners.get(id))
        .map(details -> new OwnerView(id, details, pets.forOwner(id)));
  }

  @Handler
  private void apply(OwnerRegisteredV1 e) {
    owners.put(
        e.ownerId(),
        new OwnerDetails(e.firstName(), e.lastName(), e.address(), e.city(), e.telephone()));
  }

  @Handler
  private void apply(OwnerDetailsChangedV1 e) {
    owners.put(
        e.ownerId(),
        new OwnerDetails(e.firstName(), e.lastName(), e.address(), e.city(), e.telephone()));
  }

  @Handler
  private void apply(OwnerDeletedV1 e) {
    owners.remove(e.ownerId());
  }
}
