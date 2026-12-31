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
import java.util.UUID;
import lombok.Getter;
import org.factcast.example.petclinic.events.*;
import org.factcast.factus.FilterByAggIdProperty;
import org.factcast.factus.Handler;
import org.factcast.factus.serializer.ProjectionMetaData;
import org.springframework.util.Assert;

@ProjectionMetaData(revisionId = "5")
public final class Visit extends ClinicAggregate {
  @Getter private UUID petId;
  private LocalDate visitDate;
  private boolean closed;

  public UUID visitId() {
    return aggregateId();
  }

  public static VisitBookedV1 book(
      UUID ownerId, UUID petId, UUID visitId, LocalDate date, String description) {
    validateDescription(description);
    return VisitBookedV1.builder()
        .ownerId(ownerId)
        .petId(petId)
        .visitId(visitId)
        .visitDate(date)
        .description(description)
        .build();
  }

  public VisitDescriptionChangedV1 changeDescription(UUID ownerId, String description) {
    validateDescription(description);
    return VisitDescriptionChangedV1.builder()
        .ownerId(ownerId)
        .petId(petId)
        .visitId(visitId())
        .description(description)
        .build();
  }

  public VisitRescheduledV1 reschedule(UUID ownerId, LocalDate newDate, LocalDate today) {
    requireOpen();
    Assert.isTrue(newDate.isAfter(today), "Visit date must be in the future");
    Assert.isTrue(!newDate.equals(visitDate), "Visit date is unchanged");
    return VisitRescheduledV1.builder()
        .ownerId(ownerId)
        .petId(petId)
        .visitId(visitId())
        .previousVisitDate(visitDate)
        .newVisitDate(newDate)
        .build();
  }

  public VisitCancelledV1 cancel(UUID ownerId, LocalDate today) {
    requireOpen();
    return VisitCancelledV1.builder()
        .ownerId(ownerId)
        .petId(petId)
        .visitId(visitId())
        .cancelledOn(today)
        .build();
  }

  private static void validateDescription(String description) {
    Assert.hasText(description, "A reason for the visit is required");
  }

  public void requireOpen() {
    Assert.isTrue(!closed, "Visit is already closed");
  }

  @Handler
  @FilterByAggIdProperty("visitId")
  private void apply(VisitBookedV1 e) {
    petId = e.petId();
    visitDate = e.visitDate();
  }

  @Handler
  @FilterByAggIdProperty("visitId")
  private void apply(VisitRescheduledV1 e) {
    visitDate = e.newVisitDate();
  }

  @Handler
  @FilterByAggIdProperty("visitId")
  private void apply(VisitCancelledV1 e) {
    closed = true;
  }

  @Handler
  @FilterByAggIdProperty("visitId")
  private void apply(VisitCompletedV1 e) {
    closed = true;
  }

  @Handler
  @FilterByAggIdProperty("visitId")
  private void apply(VisitDeletedV1 e) {
    markDeleted();
  }
}
