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
package org.factcast.example.petclinic.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.factcast.example.petclinic.domain.OwnerDetails;
import org.factcast.example.petclinic.projections.*;
import org.factcast.example.petclinic.service.views.*;
import org.factcast.factus.ProjectionAccessor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PetClinicQueries {
  private final ProjectionAccessor projections;
  private final VetIndex vetIndex;
  private final PetTypeCatalog petTypeCatalog;
  private final VisitIndex visitIndex;

  // Lookups read their own projections. Only writes need to load aggregates.

  // Owners

  public List<OwnerView> findOwners(String lastNamePrefix) {
    var matches = projections.fetch(OwnerIndex.class).matching(lastNamePrefix);
    if (matches.isEmpty()) return List.of();
    var pets = projections.fetch(PetIndex.class).byOwner();
    return matches.stream()
        .map(
            owner ->
                new OwnerView(
                    owner.ownerId(),
                    owner.details(),
                    pets.getOrDefault(owner.ownerId(), List.of())))
        .toList();
  }

  public Optional<OwnerView> findOwner(UUID ownerId) {
    return projections
        .fetch(OwnerIndex.class)
        .details(ownerId)
        .map(
            details ->
                new OwnerView(
                    ownerId, details, projections.fetch(PetIndex.class).forOwner(ownerId)));
  }

  public Map<UUID, OwnerDetails> ownerDetails() {
    return projections.fetch(OwnerIndex.class).all();
  }

  public OwnerDetails ownerDetails(UUID ownerId) {
    return projections.fetch(OwnerIndex.class).details(ownerId).orElseThrow();
  }

  // Pets

  public List<PetSummary> listPetSummaries() {
    var pets = projections.fetch(PetIndex.class).all();
    var owners = ownerDetails();
    // An owner can disappear between snapshot reads. Only return complete rows for pagination.
    return pets.stream()
        .filter(pet -> owners.containsKey(pet.ownerId()))
        .map(pet -> new PetSummary(pet, owners.get(pet.ownerId())))
        .toList();
  }

  public PetView findPet(UUID petId) {
    return projections.fetch(PetIndex.class).find(petId).orElseThrow();
  }

  public PetView findPetForOwner(UUID ownerId, UUID petId) {
    var pet = findPet(petId);
    if (!pet.ownerId().equals(ownerId)) throw new NoSuchElementException();
    return pet;
  }

  public Optional<PetHistory> petHistory(UUID petId) {
    return projections.fetch(PetIndex.class).find(petId).map(this::petHistory);
  }

  public PetHistory petHistory(PetView pet) {
    return petHistories(List.of(pet)).getFirst();
  }

  public List<PetHistory> petHistories(List<PetView> pets) {
    if (pets.isEmpty()) return List.of();
    // A pet's earlier visits may belong to a previous owner. Filter by the current pets' IDs.
    var history = VisitHistory.forPets(pets.stream().map(PetView::petId).toList());
    projections.update(history);
    var byPet = history.visits().stream().collect(Collectors.groupingBy(VisitView::petId));
    return pets.stream()
        .map(pet -> new PetHistory(pet, byPet.getOrDefault(pet.petId(), List.of())))
        .toList();
  }

  // Visits

  public List<VisitSummary> listVisitSummaries() {
    // The subscription can lag behind a deletion. Check each visit against the newer pet snapshot.
    var visits = visitIndex.visits();
    var petsByVisit = new HashMap<UUID, PetSummary>();
    for (var summary : listPetSummaries()) {
      summary.pet().visitIds().forEach(id -> petsByVisit.put(id, summary));
    }

    var results = new ArrayList<VisitSummary>();
    for (var visit : visits) {
      var summary = petsByVisit.get(visit.visitId());
      if (summary != null && summary.pet().petId().equals(visit.petId())) {
        results.add(new VisitSummary(visit, summary.pet(), summary.owner()));
      }
    }
    return List.copyOf(results);
  }

  public VisitSummary findVisit(UUID id) {
    var history = VisitHistory.forVisit(id);
    projections.update(history);
    var visit = history.find(id).orElseThrow();
    // The pet may have changed owners since this visit was booked.
    var pet = findPet(visit.petId());
    return new VisitSummary(visit, pet, ownerDetails(pet.ownerId()));
  }

  // Pet types

  public Map<UUID, String> petTypes() {
    return petTypeCatalog.all();
  }

  // Veterinarians and specialties

  public List<VetView> listVets() {
    projections.update(vetIndex);
    return vetIndex.all();
  }

  public VetView findVet(UUID id) {
    projections.update(vetIndex);
    return vetIndex.find(id).orElseThrow();
  }

  public VetDetails vetDetails(UUID vetId) {
    projections.update(vetIndex);
    return vetIndex.details(vetId).orElseThrow();
  }

  public Map<UUID, String> specialties() {
    projections.update(vetIndex);
    return vetIndex.specialties();
  }
}
