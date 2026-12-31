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
 * A registered pet has a new owner. Publish a single transfer to record the change for both owners
 * while keeping the pet's identity and visit history intact.
 */
@Specification(ns = "petclinic", type = "PetOwnershipTransferred", version = 1)
@Builder
public record PetOwnershipTransferredV1(
    @NonNull UUID previousOwnerId,
    @NonNull UUID newOwnerId,
    @NonNull UUID petId,
    @NonNull @IsoDate LocalDate transferredOn)
    implements EventObject {
  public PetOwnershipTransferredV1 {
    if (previousOwnerId.equals(newOwnerId)) {
      throw new IllegalArgumentException("The new owner must differ from the previous owner");
    }
  }

  @Override
  public Set<UUID> aggregateIds() {
    return Set.of(previousOwnerId, newOwnerId, petId);
  }
}
