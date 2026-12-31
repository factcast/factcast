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

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.factcast.example.petclinic.projections.*;
import org.factcast.example.petclinic.service.views.*;
import org.factcast.factus.ProjectionAccessor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PetClinicQueries {
  private final ProjectionAccessor projections;
  private final PetIndex petIndex;
  private final VetIndex vetIndex;

  // Lookups read their own projections. Only writes need to load aggregates.
  public List<OwnerView> findOwners(String lastNamePrefix) {
    return projections.fetch(OwnerIndex.class).matching(lastNamePrefix, petIndex);
  }

  public Optional<OwnerView> findOwner(UUID ownerId) {
    return projections.fetch(OwnerIndex.class).find(ownerId, petIndex);
  }

  public Optional<PetHistory> petHistory(UUID petId) {
    return petIndex
        .find(petId)
        .map(
            pet -> {
              var history = new VisitHistory(petId);
              projections.update(history);
              return new PetHistory(pet, history.visits());
            });
  }

  public List<String> listPetTypes() {
    return projections.fetch(PetTypeCatalog.class).names();
  }

  public List<VetView> listVets() {
    return vetIndex.all();
  }

  public List<PetView> listPets() {
    return petIndex.all();
  }

  public PetView findPet(UUID ownerId, UUID petId) {
    return petIndex
        .find(petId)
        .filter(pet -> ownerId == null || ownerId.equals(pet.ownerId()))
        .orElseThrow();
  }

  public List<VisitView> listVisits() {
    var visits = new VisitHistory();
    projections.update(visits);
    return visits.visits();
  }

  public VisitView findVisit(UUID id) {
    var visits = new VisitHistory();
    projections.update(visits);
    return visits.find(id).orElseThrow();
  }

  public Map<UUID, String> petTypes() {
    return projections.fetch(PetTypeCatalog.class).all();
  }

  public Map<UUID, String> specialties() {
    return projections.fetch(SpecialtyCatalog.class).all();
  }

  public VetView findVet(UUID id) {
    return listVets().stream().filter(vet -> vet.vetId().equals(id)).findFirst().orElseThrow();
  }
}
