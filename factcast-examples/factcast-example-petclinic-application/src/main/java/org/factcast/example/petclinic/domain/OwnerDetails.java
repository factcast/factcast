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

import lombok.Builder;

@Builder
public record OwnerDetails(
    String firstName, String lastName, String address, String city, String telephone) {
  public OwnerDetails {
    requireText(firstName, "First name is required");
    requireText(lastName, "Last name is required");
    requireText(address, "Address is required");
    requireText(city, "City is required");
    requireText(telephone, "Telephone is required");
  }

  private static void requireText(String value, String message) {
    if (value == null || value.isBlank()) throw new IllegalArgumentException(message);
  }
}
