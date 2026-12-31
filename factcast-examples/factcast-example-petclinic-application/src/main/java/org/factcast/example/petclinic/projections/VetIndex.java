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
import org.factcast.example.petclinic.events.*;
import org.factcast.example.petclinic.helpers.NameComparison;
import org.factcast.example.petclinic.service.views.SpecialtyView;
import org.factcast.example.petclinic.service.views.VetDetails;
import org.factcast.example.petclinic.service.views.VetView;
import org.factcast.factus.Handler;
import org.factcast.factus.projection.LocalManagedProjection;
import org.springframework.stereotype.Component;

@Component
public final class VetIndex extends LocalManagedProjection {
  private VetIndex() {}

  private record IndexedVet(
      UUID vetId, String firstName, String lastName, Set<UUID> specialtyIds) {}

  private record Directory(List<VetView> vets, Map<UUID, String> specialties) {
    Optional<VetView> find(UUID id) {
      return vets.stream().filter(vet -> vet.vetId().equals(id)).findFirst();
    }

    VetDetails details(VetView vet) {
      var assigned = vet.specialtyIds();
      var available =
          specialties.entrySet().stream()
              .filter(entry -> !assigned.contains(entry.getKey()))
              .map(entry -> new SpecialtyView(entry.getKey(), entry.getValue()))
              .sorted(comparing(SpecialtyView::name))
              .toList();
      return new VetDetails(vet, available);
    }
  }

  // Factus serializes updates. Only the writer touches these maps during a catch-up.
  private final Map<UUID, IndexedVet> vets = new HashMap<>();
  private final Map<UUID, String> specialties = new HashMap<>();
  private volatile Directory directory = new Directory(List.of(), Map.of());

  @Override
  public void onComplete() {
    var views =
        vets.values().stream()
            .map(this::view)
            .sorted(comparing(VetView::lastName).thenComparing(VetView::firstName))
            .toList();
    // Publish the assignments and the full set of specialties, including unassigned ones, together.
    directory = new Directory(views, Map.copyOf(specialties));
  }

  private VetView view(IndexedVet vet) {
    var assigned =
        vet.specialtyIds().stream()
            .map(id -> new SpecialtyView(id, specialties.getOrDefault(id, "Unknown specialty")))
            .sorted(comparing(SpecialtyView::name))
            .toList();
    return new VetView(vet.vetId(), vet.firstName(), vet.lastName(), assigned);
  }

  public List<VetView> all() {
    return directory.vets();
  }

  public Optional<VetView> find(UUID id) {
    return directory.find(id);
  }

  public Optional<VetDetails> details(UUID id) {
    // Keep both lists on the same directory even if another request finishes an update.
    var current = directory;
    return current.find(id).map(current::details);
  }

  public Map<UUID, String> specialties() {
    return directory.specialties();
  }

  public boolean hasSpecialty(UUID specialtyId) {
    return specialties().containsKey(specialtyId);
  }

  public boolean specialtyNameTaken(UUID specialtyId, String name) {
    return NameComparison.takenByOther(specialties(), specialtyId, name);
  }

  public boolean specialtyInUse(UUID id) {
    return all().stream()
        .flatMap(vet -> vet.specialties().stream())
        .anyMatch(specialty -> specialty.specialtyId().equals(id));
  }

  @Handler
  private void apply(VetRegisteredV1 e) {
    vets.put(e.vetId(), new IndexedVet(e.vetId(), e.firstName(), e.lastName(), new HashSet<>()));
  }

  @Handler
  private void apply(SpecialtyAddedV1 e) {
    specialties.put(e.specialtyId(), e.name());
  }

  @Handler
  private void apply(SpecialtyAssignedToVetV1 e) {
    vets.get(e.vetId()).specialtyIds().add(e.specialtyId());
  }

  @Handler
  private void apply(SpecialtyRemovedFromVetV1 e) {
    vets.get(e.vetId()).specialtyIds().remove(e.specialtyId());
  }

  @Handler
  private void apply(VetDeletedV1 e) {
    vets.remove(e.vetId());
  }

  @Handler
  private void apply(VetRenamedV1 e) {
    var vet = vets.get(e.vetId());
    vets.put(e.vetId(), new IndexedVet(e.vetId(), e.firstName(), e.lastName(), vet.specialtyIds()));
  }

  @Handler
  private void apply(SpecialtyDeletedV1 e) {
    specialties.remove(e.specialtyId());
  }

  @Handler
  private void apply(SpecialtyRenamedV1 e) {
    specialties.put(e.specialtyId(), e.name());
  }
}
