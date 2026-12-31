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

import jakarta.annotation.PostConstruct;
import java.util.*;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.factcast.example.petclinic.events.*;
import org.factcast.example.petclinic.service.views.VetView;
import org.factcast.factus.Handler;
import org.factcast.factus.ProjectionAccessor;
import org.factcast.factus.projection.LocalManagedProjection;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class VetIndex extends LocalManagedProjection {
  private final ProjectionAccessor projections;

  // Factus serializes updates. Only the writer touches these maps during a catch-up.
  private final Map<UUID, VetView> vets = new HashMap<>();
  private final Map<UUID, String> specialties = new HashMap<>();
  private volatile List<VetView> directory = List.of();

  @PostConstruct
  @Scheduled(
      initialDelayString = "${petclinic.vet-index.refresh-delay}",
      fixedDelayString = "${petclinic.vet-index.refresh-delay}")
  private void refresh() {
    projections.update(this);
  }

  @Override
  public void onComplete() {
    // Readers keep seeing the previous directory until all events in this update are applied.
    directory =
        vets.values().stream()
            .sorted(comparing(VetView::lastName).thenComparing(VetView::firstName))
            .toList();
  }

  public List<VetView> all() {
    return directory;
  }

  @Handler
  private void apply(VetRegisteredV1 e) {
    vets.put(e.vetId(), new VetView(e.vetId(), e.firstName(), e.lastName(), List.of()));
  }

  @Handler
  private void apply(SpecialtyAddedV1 e) {
    specialties.put(e.specialtyId(), e.name());
  }

  @Handler
  private void apply(SpecialtyAssignedToVetV1 e) {
    var vet = vets.get(e.vetId());
    var names = new ArrayList<>(vet.specialties());
    names.add(specialties.get(e.specialtyId()));
    names.sort(String::compareTo);
    vets.put(e.vetId(), new VetView(e.vetId(), vet.firstName(), vet.lastName(), names));
  }

  @Handler
  private void apply(VetDeletedV1 e) {
    vets.remove(e.vetId());
  }

  @Handler
  private void apply(VetDetailsChangedV1 e) {
    var names = e.specialtyIds().stream().map(specialties::get).sorted().toList();
    vets.put(e.vetId(), new VetView(e.vetId(), e.firstName(), e.lastName(), names));
  }

  @Handler
  private void apply(SpecialtyDeletedV1 e) {
    specialties.remove(e.specialtyId());
  }

  @Handler
  private void apply(SpecialtyRenamedV1 e) {
    String oldName = specialties.put(e.specialtyId(), e.name());
    vets.replaceAll(
        (id, vet) -> {
          var names =
              vet.specialties().stream()
                  .map(name -> name.equals(oldName) ? e.name() : name)
                  .sorted()
                  .toList();
          return new VetView(id, vet.firstName(), vet.lastName(), names);
        });
  }
}
