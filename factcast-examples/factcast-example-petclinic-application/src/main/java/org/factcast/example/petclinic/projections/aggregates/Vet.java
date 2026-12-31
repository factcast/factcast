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

import java.util.*;
import lombok.Getter;
import org.factcast.example.petclinic.events.*;
import org.factcast.factus.FilterByAggIdProperty;
import org.factcast.factus.Handler;
import org.factcast.factus.serializer.ProjectionMetaData;

@ProjectionMetaData(revisionId = "2")
public final class Vet extends ClinicAggregate {
  @Getter private String firstName;
  @Getter private String lastName;
  private final Set<UUID> specialtyIds = new HashSet<>();

  public UUID vetId() {
    return aggregateId();
  }

  public Set<UUID> specialtyIds() {
    return Set.copyOf(specialtyIds);
  }

  @Handler
  @FilterByAggIdProperty("vetId")
  private void apply(VetRegisteredV1 e) {
    firstName = e.firstName();
    lastName = e.lastName();
  }

  @Handler
  @FilterByAggIdProperty("vetId")
  private void apply(SpecialtyAssignedToVetV1 e) {
    specialtyIds.add(e.specialtyId());
  }

  @Handler
  @FilterByAggIdProperty("vetId")
  private void apply(VetDeletedV1 e) {
    markDeleted();
  }

  @Handler
  @FilterByAggIdProperty("vetId")
  private void apply(VetDetailsChangedV1 e) {
    firstName = e.firstName();
    lastName = e.lastName();
    specialtyIds.clear();
    specialtyIds.addAll(e.specialtyIds());
  }
}
