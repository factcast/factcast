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

@ProjectionMetaData(revisionId = "4")
public final class Pet extends ClinicAggregate {
  @Getter private UUID ownerId;
  @Getter private PetDetails details;
  @Getter private LocalDate diedOn;
  private final List<UUID> visitIds = new ArrayList<>();
  // Only actual attendance constrains lifetime corrections. A booking can go unattended.
  private final Map<UUID, LocalDate> completedVisits = new HashMap<>();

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

  public void requireOwner(UUID expectedOwnerId) {
    Assert.isTrue(
        ownerId.equals(expectedOwnerId), "Ownership has changed since you opened this page.");
  }

  public static PetRegisteredV1 register(
      UUID ownerId, UUID petId, PetDetails details, LocalDate today) {
    validateDetails(details, today);
    return PetRegisteredV1.builder()
        .ownerId(ownerId)
        .petId(petId)
        .name(details.name())
        .birthDate(details.birthDate())
        .petTypeId(details.petTypeId())
        .build();
  }

  public PetDetailsChangedV1 changeDetails(PetDetails updated, LocalDate today) {
    validateDetails(updated, today);
    LocalDate birth = updated.birthDate();
    Assert.isTrue(!deceased() || !birth.isAfter(diedOn), "Birth date follows death");
    Assert.isTrue(
        completedVisits.values().stream().noneMatch(birth::isAfter),
        "Birth date cannot be after a completed visit");
    return PetDetailsChangedV1.builder()
        .ownerId(ownerId)
        .petId(petId())
        .name(updated.name())
        .birthDate(birth)
        .petTypeId(updated.petTypeId())
        .build();
  }

  private static void validateDetails(PetDetails details, LocalDate today) {
    Assert.notNull(details, "Pet details are required");
    Assert.hasText(details.name(), "Pet name is required");
    Assert.notNull(details.petTypeId(), "Pet type is required");
    Assert.notNull(details.birthDate(), "Birth date is required");
    Assert.isTrue(!details.birthDate().isAfter(today), "Birth date cannot be in the future");
  }

  public PetOwnershipTransferredV1 transferOwnership(
      UUID previousOwnerId, UUID newOwnerId, LocalDate today) {
    requireOwner(previousOwnerId);
    requireLiving();
    Assert.isTrue(!ownerId.equals(newOwnerId), "Choose a different owner");
    return PetOwnershipTransferredV1.builder()
        .petId(petId())
        .previousOwnerId(ownerId)
        .newOwnerId(newOwnerId)
        .transferredOn(today)
        .build();
  }

  public PetDeceasedV1 recordDeath(LocalDate date, LocalDate today) {
    requireLiving();
    Assert.isTrue(
        !date.isBefore(details.birthDate()) && !date.isAfter(today),
        "Date of death must be between birth and today");
    Assert.isTrue(
        completedVisits.values().stream().noneMatch(date::isBefore),
        "Date of death cannot be before a completed visit");
    return PetDeceasedV1.builder().ownerId(ownerId).petId(petId()).diedOn(date).build();
  }

  public VisitCompletedV1 completeVisit(UUID visitId, LocalDate completedOn, LocalDate today) {
    Assert.isTrue(visitIds.contains(visitId), "Visit does not belong to this pet");
    Assert.isTrue(!completedOn.isAfter(today), "A visit cannot be completed in the future");
    requireVisitDate(completedOn);
    return VisitCompletedV1.builder()
        .ownerId(ownerId)
        .petId(petId())
        .visitId(visitId)
        .completedOn(completedOn)
        .build();
  }

  public void requireVisitDate(LocalDate date) {
    Assert.isTrue(!date.isBefore(details.birthDate()), "Visit predates birth");
    Assert.isTrue(!deceased() || !date.isAfter(diedOn), "Visit follows death");
  }

  @Handler
  @FilterByAggIdProperty("petId")
  private void apply(PetRegisteredV1 e) {
    ownerId = e.ownerId();
    details = new PetDetails(e.name(), e.birthDate(), e.petTypeId());
  }

  @Handler
  @FilterByAggIdProperty("petId")
  private void apply(PetDetailsChangedV1 e) {
    details = new PetDetails(e.name(), e.birthDate(), e.petTypeId());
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
  private void apply(VisitCompletedV1 e) {
    completedVisits.put(e.visitId(), e.completedOn());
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
    completedVisits.remove(e.visitId());
  }
}
