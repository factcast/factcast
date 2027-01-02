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
package org.factcast.example.petclinic.events;

import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import lombok.Builder;
import lombok.NonNull;
import org.factcast.factus.event.EventObject;
import org.factcast.factus.event.Specification;

/**
 * A booked visit has been called off. Publish this to remove the appointment from the schedule
 * while retaining its history. Use {@link VisitRescheduledV1} when the booking moves to another
 * date.
 */
@Specification(ns = "petclinic", type = "VisitCancelled", version = 1)
@Builder
public record VisitCancelledV1(
    @NonNull UUID ownerId,
    @NonNull UUID petId,
    @NonNull UUID visitId,
    @NonNull @IsoDate LocalDate cancelledOn)
    implements EventObject {
  @Override
  public Set<UUID> aggregateIds() {
    return Set.of(ownerId, petId, visitId);
  }
}
