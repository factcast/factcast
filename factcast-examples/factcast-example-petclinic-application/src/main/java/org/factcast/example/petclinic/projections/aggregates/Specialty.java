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
public final class Specialty extends ClinicAggregate {
  @Getter private String name;

  public UUID specialtyId() {
    return aggregateId();
  }

  public static SpecialtyAddedV1 add(UUID id, String name) {
    return new SpecialtyAddedV1(id, validatedName(name));
  }

  public SpecialtyRenamedV1 rename(String name) {
    return new SpecialtyRenamedV1(specialtyId(), validatedName(name));
  }

  private static String validatedName(String name) {
    Assert.hasText(name, "Specialty is required");
    return name.strip();
  }

  @Handler
  @FilterByAggIdProperty("specialtyId")
  private void apply(SpecialtyAddedV1 event) {
    name = event.name();
  }

  @Handler
  @FilterByAggIdProperty("specialtyId")
  private void apply(SpecialtyDeletedV1 e) {
    markDeleted();
  }

  @Handler
  @FilterByAggIdProperty("specialtyId")
  private void apply(SpecialtyRenamedV1 e) {
    name = e.name();
  }
}
