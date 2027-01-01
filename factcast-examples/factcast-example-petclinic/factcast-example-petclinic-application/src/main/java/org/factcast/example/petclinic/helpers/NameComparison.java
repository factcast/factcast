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
package org.factcast.example.petclinic.helpers;

import java.util.Map;
import java.util.UUID;

public final class NameComparison {
  private NameComparison() {}

  public static boolean same(String first, String second) {
    // Older facts can contain surrounding whitespace. Compare without changing the recorded names.
    return first.strip().equalsIgnoreCase(second.strip());
  }

  public static boolean takenByOther(Map<UUID, String> names, UUID id, String name) {
    return names.entrySet().stream()
        .anyMatch(entry -> !entry.getKey().equals(id) && same(entry.getValue(), name));
  }
}
