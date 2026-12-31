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
import org.factcast.example.petclinic.events.*;
import org.factcast.factus.FilterByAggIdProperty;
import org.factcast.factus.Handler;
import org.factcast.factus.serializer.ProjectionMetaData;
import org.springframework.util.Assert;

@ProjectionMetaData(revisionId = "4")
public final class Vet extends ClinicAggregate {
  private final Set<UUID> specialtyIds = new HashSet<>();

  public UUID vetId() {
    return aggregateId();
  }

  public static VetRegisteredV1 register(UUID id, String firstName, String lastName) {
    validateName(firstName, lastName);
    return new VetRegisteredV1(id, firstName, lastName);
  }

  public VetRenamedV1 rename(String firstName, String lastName) {
    validateName(firstName, lastName);
    return VetRenamedV1.builder().vetId(vetId()).firstName(firstName).lastName(lastName).build();
  }

  public SpecialtyAssignedToVetV1 assignSpecialty(UUID specialtyId) {
    Assert.isTrue(!specialtyIds.contains(specialtyId), "Specialty already assigned");
    return SpecialtyAssignedToVetV1.builder().vetId(vetId()).specialtyId(specialtyId).build();
  }

  public SpecialtyRemovedFromVetV1 removeSpecialty(UUID specialtyId) {
    Assert.isTrue(specialtyIds.contains(specialtyId), "Specialty is not assigned");
    return SpecialtyRemovedFromVetV1.builder().vetId(vetId()).specialtyId(specialtyId).build();
  }

  private static void validateName(String firstName, String lastName) {
    Assert.hasText(firstName, "First name is required");
    Assert.hasText(lastName, "Last name is required");
  }

  @Handler
  @FilterByAggIdProperty("vetId")
  private void apply(VetRegisteredV1 e) {
    // Registration establishes that this vet exists. Only the directory needs the name.
  }

  @Handler
  @FilterByAggIdProperty("vetId")
  private void apply(SpecialtyAssignedToVetV1 e) {
    specialtyIds.add(e.specialtyId());
  }

  @Handler
  @FilterByAggIdProperty("vetId")
  private void apply(SpecialtyRemovedFromVetV1 e) {
    specialtyIds.remove(e.specialtyId());
  }

  @Handler
  @FilterByAggIdProperty("vetId")
  private void apply(VetDeletedV1 e) {
    markDeleted();
  }
}
