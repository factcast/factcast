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

import java.util.Set;
import java.util.UUID;
import lombok.Builder;
import lombok.NonNull;
import org.factcast.factus.event.EventObject;
import org.factcast.factus.event.Specification;

/**
 * The clinic now recognizes a new category of pet. Publish this to make the category available when
 * registering or editing pets, even before the clinic sees its first pet of that type.
 */
@Specification(ns = "petclinic", type = "PetTypeAdded", version = 1)
@Builder
public record PetTypeAddedV1(@NonNull UUID petTypeId, @NonNull String name) implements EventObject {
  @Override
  public Set<UUID> aggregateIds() {
    return Set.of(petTypeId);
  }
}
