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
package org.factcast.example.petclinic.service.views;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.factcast.example.petclinic.domain.PetDetails;

public record PetView(
    UUID petId,
    UUID ownerId,
    PetDetails details,
    String petTypeName,
    LocalDate diedOn,
    List<UUID> visitIds) {
  public PetView {
    visitIds = List.copyOf(visitIds);
  }

  public boolean deceased() {
    return diedOn != null;
  }
}
