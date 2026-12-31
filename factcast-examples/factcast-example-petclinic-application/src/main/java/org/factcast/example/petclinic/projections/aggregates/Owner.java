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
import org.factcast.core.spec.FactSpec;
import org.factcast.example.petclinic.domain.OwnerDetails;
import org.factcast.example.petclinic.events.*;
import org.factcast.factus.FilterByAggIdProperty;
import org.factcast.factus.Handler;
import org.factcast.factus.serializer.ProjectionMetaData;
import org.springframework.util.Assert;

@ProjectionMetaData(revisionId = "2")
public final class Owner extends ClinicAggregate {
  @Getter private OwnerDetails details;
  private final Set<UUID> petIds = new HashSet<>();

  public UUID ownerId() {
    return aggregateId();
  }

  public Set<UUID> petIds() {
    return Set.copyOf(petIds);
  }

  public static OwnerRegisteredV1 register(UUID ownerId, OwnerDetails details) {
    validateDetails(details);
    return OwnerRegisteredV1.builder()
        .ownerId(ownerId)
        .firstName(details.firstName())
        .lastName(details.lastName())
        .address(details.address())
        .city(details.city())
        .telephone(details.telephone())
        .build();
  }

  public OwnerDetailsChangedV1 changeDetails(OwnerDetails details) {
    validateDetails(details);
    return OwnerDetailsChangedV1.builder()
        .ownerId(ownerId())
        .firstName(details.firstName())
        .lastName(details.lastName())
        .address(details.address())
        .city(details.city())
        .telephone(details.telephone())
        .build();
  }

  private static void validateDetails(OwnerDetails details) {
    Assert.notNull(details, "Owner details are required");
    Assert.hasText(details.firstName(), "First name is required");
    Assert.hasText(details.lastName(), "Last name is required");
    Assert.hasText(details.address(), "Address is required");
    Assert.hasText(details.city(), "City is required");
    Assert.hasText(details.telephone(), "Telephone is required");
  }

  @Handler
  @FilterByAggIdProperty("ownerId")
  private void apply(OwnerRegisteredV1 e) {
    details = new OwnerDetails(e.firstName(), e.lastName(), e.address(), e.city(), e.telephone());
  }

  @Handler
  @FilterByAggIdProperty("ownerId")
  private void apply(OwnerDetailsChangedV1 e) {
    details = new OwnerDetails(e.firstName(), e.lastName(), e.address(), e.city(), e.telephone());
  }

  @Handler
  @FilterByAggIdProperty("ownerId")
  private void apply(PetRegisteredV1 e) {
    petIds.add(e.petId());
  }

  /**
   * Factus discovers the filter for {@code previousOwnerId} on the transfer handler. A separate
   * specification for {@code newOwnerId} lets either owner receive the same transfer while
   * excluding matches on {@code petId} alone.
   *
   * <p>Keep this example in the Factus filtering guide to show how {@link FilterByAggIdProperty}
   * and {@code postprocess} let one event update both owners and the pet.
   */
  @Override
  public Collection<FactSpec> postprocess(Collection<FactSpec> discovered) {
    var specs = new ArrayList<>(discovered);
    if (ownerId() != null) {
      specs.add(
          FactSpec.from(PetOwnershipTransferredV1.class).aggIdProperty("newOwnerId", ownerId()));
    }
    return specs;
  }

  @Handler
  @FilterByAggIdProperty("previousOwnerId")
  private void apply(PetOwnershipTransferredV1 e) {
    if (ownerId().equals(e.previousOwnerId())) {
      petIds.remove(e.petId());
    }
    if (ownerId().equals(e.newOwnerId())) {
      petIds.add(e.petId());
    }
  }

  @Handler
  @FilterByAggIdProperty("ownerId")
  private void apply(OwnerDeletedV1 e) {
    markDeleted();
  }

  @Handler
  @FilterByAggIdProperty("ownerId")
  private void apply(PetDeletedV1 e) {
    petIds.remove(e.petId());
  }
}
