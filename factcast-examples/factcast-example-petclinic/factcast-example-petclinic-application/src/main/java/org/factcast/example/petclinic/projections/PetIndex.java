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

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;
import org.factcast.example.petclinic.domain.PetDetails;
import org.factcast.example.petclinic.events.*;
import org.factcast.example.petclinic.helpers.NameComparison;
import org.factcast.example.petclinic.service.views.PetView;
import org.factcast.factus.Handler;
import org.factcast.factus.projection.SnapshotProjection;
import org.factcast.factus.serializer.ProjectionMetaData;

@ProjectionMetaData(revisionId = "2")
public final class PetIndex implements SnapshotProjection {
  private static final Comparator<PetView> BY_NAME =
      Comparator.comparing(pet -> pet.details().name());
  private final Map<UUID, IndexedPet> pets = new HashMap<>();
  private final Map<UUID, String> typeNames = new HashMap<>();

  private static final class IndexedPet {
    private UUID petId;
    private UUID ownerId;
    private PetDetails details;
    private LocalDate diedOn;
    private final List<UUID> visitIds = new ArrayList<>();
  }

  private PetIndex() {}

  public List<PetView> all() {
    return pets.values().stream().map(this::view).sorted(BY_NAME).toList();
  }

  public Optional<PetView> find(UUID id) {
    return Optional.ofNullable(pets.get(id)).map(this::view);
  }

  private PetView view(IndexedPet pet) {
    // Resolve the label at read time so a rename updates just one entry in the snapshot.
    return new PetView(
        pet.petId,
        pet.ownerId,
        pet.details,
        typeNames.getOrDefault(pet.details.petTypeId(), "Unknown pet type"),
        pet.diedOn,
        pet.visitIds);
  }

  public boolean hasType(UUID typeId) {
    return typeNames.containsKey(typeId);
  }

  public boolean typeNameTaken(UUID petTypeId, String name) {
    return NameComparison.takenByOther(typeNames, petTypeId, name);
  }

  public boolean typeInUse(UUID typeId) {
    return pets.values().stream().anyMatch(pet -> typeId.equals(pet.details.petTypeId()));
  }

  public boolean nameTaken(UUID ownerId, UUID exceptPetId, String name) {
    return pets.values().stream()
        .filter(pet -> pet.ownerId.equals(ownerId) && !pet.petId.equals(exceptPetId))
        .anyMatch(pet -> NameComparison.same(pet.details.name(), name));
  }

  public List<PetView> forOwner(UUID ownerId) {
    return pets.values().stream()
        .filter(pet -> pet.ownerId.equals(ownerId))
        .map(this::view)
        .sorted(BY_NAME)
        .toList();
  }

  public Map<UUID, List<PetView>> byOwner() {
    return Map.copyOf(
        all().stream()
            .collect(Collectors.groupingBy(PetView::ownerId, Collectors.toUnmodifiableList())));
  }

  @Handler
  private void apply(PetTypeAddedV1 e) {
    typeNames.put(e.petTypeId(), e.name());
  }

  @Handler
  private void apply(PetTypeRenamedV1 e) {
    typeNames.put(e.petTypeId(), e.name());
  }

  @Handler
  private void apply(PetTypeDeletedV1 e) {
    typeNames.remove(e.petTypeId());
  }

  @Handler
  private void apply(PetRegisteredV1 e) {
    var pet = new IndexedPet();
    pet.petId = e.petId();
    pet.ownerId = e.ownerId();
    pet.details = new PetDetails(e.name(), e.birthDate(), e.petTypeId());
    pets.put(e.petId(), pet);
  }

  @Handler
  private void apply(PetDetailsChangedV1 e) {
    pets.get(e.petId()).details = new PetDetails(e.name(), e.birthDate(), e.petTypeId());
  }

  @Handler
  private void apply(PetOwnershipTransferredV1 e) {
    pets.get(e.petId()).ownerId = e.newOwnerId();
  }

  @Handler
  private void apply(PetDeceasedV1 e) {
    pets.get(e.petId()).diedOn = e.diedOn();
  }

  @Handler
  private void apply(VisitBookedV1 e) {
    pets.get(e.petId()).visitIds.add(e.visitId());
  }

  @Handler
  private void apply(PetDeletedV1 e) {
    pets.remove(e.petId());
  }

  @Handler
  private void apply(VisitDeletedV1 e) {
    pets.get(e.petId()).visitIds.remove(e.visitId());
  }
}
