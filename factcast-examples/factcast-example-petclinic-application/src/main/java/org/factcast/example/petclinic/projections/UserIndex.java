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
package org.factcast.example.petclinic.projections;

import java.util.*;
import org.factcast.example.petclinic.events.UserCreatedV1;
import org.factcast.factus.Handler;
import org.factcast.factus.projection.SnapshotProjection;
import org.factcast.factus.serializer.ProjectionMetaData;

// tag::user-index[]
@ProjectionMetaData(revisionId = "1")
public final class UserIndex implements SnapshotProjection {
  private final Set<String> usernames = new HashSet<>();

  private UserIndex() {}

  public boolean contains(String name) {
    return usernames.contains(name);
  }

  @Handler
  private void apply(UserCreatedV1 event) {
    usernames.add(event.username());
  }
}
// end::user-index[]
