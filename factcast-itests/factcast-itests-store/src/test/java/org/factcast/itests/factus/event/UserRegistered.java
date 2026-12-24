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
package org.factcast.itests.factus.event;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import java.util.Set;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import lombok.experimental.Accessors;
import org.factcast.factus.event.EventObject;
import org.factcast.factus.event.Specification;
import org.factcast.factus.shred.CryptoContainer;
import org.factcast.factus.shred.CryptoSubjectId;

@Getter
@Accessors(fluent = false)
@NoArgsConstructor(access = AccessLevel.PRIVATE)
@JsonAutoDetect(
    fieldVisibility = JsonAutoDetect.Visibility.ANY,
    getterVisibility = JsonAutoDetect.Visibility.NONE)
@Specification(ns = "shred-example", type = "UserRegistered", version = 1)
public class UserRegistered implements EventObject {
  private UUID userId;
  private String userName;
  private CryptoContainer<String> email;

  public UserRegistered(@NonNull UUID userId, @NonNull String userName, @NonNull String email) {
    this.userId = userId;
    this.userName = userName;
    // The schema registry generates this wrapper for fields marked encrypted(userSubject).
    this.email = new CryptoContainer<>(email, CryptoSubjectId.of(() -> userId));
  }

  @Override
  public Set<UUID> aggregateIds() {
    return Set.of(userId);
  }
}
