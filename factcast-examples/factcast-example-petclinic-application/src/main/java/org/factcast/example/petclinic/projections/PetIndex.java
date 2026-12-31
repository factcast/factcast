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
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.factcast.core.Fact;
import org.factcast.core.spec.FactSpecCoordinates;
import org.factcast.example.petclinic.domain.PetDetails;
import org.factcast.example.petclinic.events.*;
import org.factcast.example.petclinic.service.views.PetView;
import org.factcast.factus.Factus;
import org.factcast.factus.Handler;
import org.factcast.factus.projection.LocalSubscribedProjection;
import org.factcast.factus.projector.FactSpecProvider;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class PetIndex extends LocalSubscribedProjection {
  private static final Comparator<PetView> BY_NAME =
      Comparator.comparing(pet -> pet.details().name());
  // Factus applies events in order. Concurrent readers see immutable pet views.
  private final Map<UUID, PetView> pets = new ConcurrentHashMap<>();

  private final Factus factus;
  private final FactSpecProvider specs;
  private Set<FactSpecCoordinates> handled;

  @PostConstruct
  private void subscribe() throws TimeoutException {
    handled =
        specs.forProjection(this).stream()
            .map(FactSpecCoordinates::from)
            .collect(Collectors.toUnmodifiableSet());
    // Replay existing pets before serving requests. Factus closes the subscription on shutdown.
    factus.subscribeAndBlock(this).awaitCatchup(30_000);
  }

  public void awaitPublished(List<Fact> facts) {
    // A batch can end with an unrelated event, such as OwnerDeleted after PetDeleted.
    for (var fact : facts.reversed()) {
      if (handled.contains(FactSpecCoordinates.from(fact))) {
        try {
          factus.waitFor(this, fact.id(), Duration.ofSeconds(10), attempt -> 10);
        } catch (TimeoutException timeout) {
          throw new IllegalStateException(
              "Events committed but the pet index has not caught up", timeout);
        }
        return;
      }
    }
  }

  public Optional<PetView> find(UUID id) {
    return Optional.ofNullable(pets.get(id));
  }

  List<PetView> forOwner(UUID ownerId) {
    return pets.values().stream()
        .filter(pet -> pet.ownerId().equals(ownerId))
        .sorted(BY_NAME)
        .toList();
  }

  Map<UUID, List<PetView>> byOwner() {
    return pets.values().stream().sorted(BY_NAME).collect(Collectors.groupingBy(PetView::ownerId));
  }

  @Handler
  private void apply(PetRegisteredV1 e) {
    var details = new PetDetails(e.name(), e.birthDate(), e.petType());
    pets.put(e.petId(), new PetView(e.petId(), e.ownerId(), details, null, List.of()));
  }

  @Handler
  private void apply(PetDetailsChangedV1 e) {
    var pet = pets.get(e.petId());
    var details = new PetDetails(e.name(), e.birthDate(), e.petType());
    pets.put(
        e.petId(), new PetView(e.petId(), pet.ownerId(), details, pet.diedOn(), pet.visitIds()));
  }

  @Handler
  private void apply(PetOwnershipTransferredV1 e) {
    var pet = pets.get(e.petId());
    pets.put(
        e.petId(),
        new PetView(e.petId(), e.newOwnerId(), pet.details(), pet.diedOn(), pet.visitIds()));
  }

  @Handler
  private void apply(PetDeceasedV1 e) {
    var pet = pets.get(e.petId());
    pets.put(
        e.petId(),
        new PetView(e.petId(), pet.ownerId(), pet.details(), e.diedOn(), pet.visitIds()));
  }

  @Handler
  private void apply(VisitBookedV1 e) {
    updateVisits(e.petId(), visits -> visits.add(e.visitId()));
  }

  public List<PetView> all() {
    return pets.values().stream().sorted(BY_NAME).toList();
  }

  @Handler
  private void apply(PetDeletedV1 e) {
    pets.remove(e.petId());
  }

  @Handler
  private void apply(VisitDeletedV1 e) {
    updateVisits(e.petId(), visits -> visits.remove(e.visitId()));
  }

  private void updateVisits(UUID petId, Consumer<List<UUID>> change) {
    var pet = pets.get(petId);
    var visits = new ArrayList<>(pet.visitIds());
    change.accept(visits);
    pets.put(petId, new PetView(petId, pet.ownerId(), pet.details(), pet.diedOn(), visits));
  }
}
