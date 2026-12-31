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
package org.factcast.example.petclinic.projections.aggregates;

import java.time.LocalDate;
import java.util.*;
import lombok.Getter;
import org.factcast.example.petclinic.domain.PetDetails;
import org.factcast.example.petclinic.events.*;
import org.factcast.factus.FilterByAggIdProperty;
import org.factcast.factus.Handler;
import org.factcast.factus.serializer.ProjectionMetaData;
import org.springframework.util.Assert;

@ProjectionMetaData(revisionId = "2")
public final class Pet extends ClinicAggregate {
  @Getter private UUID ownerId;
  @Getter private PetDetails details;
  @Getter private LocalDate diedOn;
  private final List<UUID> visitIds = new ArrayList<>();

  public UUID petId() {
    return aggregateId();
  }

  public List<UUID> visitIds() {
    return List.copyOf(visitIds);
  }

  public boolean deceased() {
    return diedOn != null;
  }

  public void requireLiving() {
    Assert.isTrue(!deceased(), "Pet is deceased");
  }

  @Handler
  @FilterByAggIdProperty("petId")
  private void apply(PetRegisteredV1 e) {
    ownerId = e.ownerId();
    details = new PetDetails(e.name(), e.birthDate(), e.petType());
  }

  @Handler
  @FilterByAggIdProperty("petId")
  private void apply(PetDetailsChangedV1 e) {
    details = new PetDetails(e.name(), e.birthDate(), e.petType());
  }

  @Handler
  @FilterByAggIdProperty("petId")
  private void apply(PetOwnershipTransferredV1 e) {
    ownerId = e.newOwnerId();
  }

  @Handler
  @FilterByAggIdProperty("petId")
  private void apply(PetDeceasedV1 e) {
    diedOn = e.diedOn();
  }

  @Handler
  @FilterByAggIdProperty("petId")
  private void apply(VisitBookedV1 e) {
    visitIds.add(e.visitId());
  }

  @Handler
  @FilterByAggIdProperty("petId")
  private void apply(PetDeletedV1 e) {
    markDeleted();
  }

  @Handler
  @FilterByAggIdProperty("petId")
  private void apply(VisitDeletedV1 e) {
    visitIds.remove(e.visitId());
  }
}
