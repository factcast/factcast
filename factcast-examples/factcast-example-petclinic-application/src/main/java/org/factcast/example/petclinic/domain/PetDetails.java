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
package org.factcast.example.petclinic.domain;

import java.time.LocalDate;
import lombok.NonNull;

public record PetDetails(String name, @NonNull LocalDate birthDate, String petType) {
  public PetDetails {
    if (name == null || name.isBlank()) throw new IllegalArgumentException("Pet name is required");
    if (petType == null || petType.isBlank())
      throw new IllegalArgumentException("Pet type is required");
  }
}
