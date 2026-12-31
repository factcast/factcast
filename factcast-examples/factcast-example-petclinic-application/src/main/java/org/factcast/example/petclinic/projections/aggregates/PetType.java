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

import java.util.UUID;
import lombok.Getter;
import org.factcast.example.petclinic.events.*;
import org.factcast.factus.FilterByAggIdProperty;
import org.factcast.factus.Handler;
import org.factcast.factus.serializer.ProjectionMetaData;
import org.springframework.util.Assert;

@ProjectionMetaData(revisionId = "2")
public final class PetType extends ClinicAggregate {
  @Getter private String name;

  public UUID petTypeId() {
    return aggregateId();
  }

  public static PetTypeAddedV1 add(UUID id, String name) {
    return new PetTypeAddedV1(id, validatedName(name));
  }

  public PetTypeRenamedV1 rename(String name) {
    return new PetTypeRenamedV1(petTypeId(), validatedName(name));
  }

  private static String validatedName(String name) {
    Assert.hasText(name, "Pet type is required");
    return name.strip();
  }

  @Handler
  @FilterByAggIdProperty("petTypeId")
  private void apply(PetTypeAddedV1 event) {
    name = event.name();
  }

  @Handler
  @FilterByAggIdProperty("petTypeId")
  private void apply(PetTypeDeletedV1 e) {
    markDeleted();
  }

  @Handler
  @FilterByAggIdProperty("petTypeId")
  private void apply(PetTypeRenamedV1 e) {
    name = e.name();
  }
}
