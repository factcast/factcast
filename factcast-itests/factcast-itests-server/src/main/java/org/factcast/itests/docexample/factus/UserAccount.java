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
package org.factcast.itests.docexample.factus;

import org.factcast.factus.Handler;
import org.factcast.factus.projection.Aggregate;
import org.factcast.factus.serializer.ProjectionMetaData;
import org.factcast.itests.docexample.factus.event.UserAdded;
import org.factcast.itests.docexample.factus.event.UserRemoved;

@ProjectionMetaData(revisionId = "1")
public class UserAccount extends Aggregate {
  private boolean active;

  @Handler
  void apply(UserAdded event) {
    active = true;
  }

  @Handler
  void apply(UserRemoved event) {
    active = false;
  }

  public UserRemoved remove() {
    if (!active) {
      throw new IllegalStateException("User already removed");
    }
    // Only the handler changes state, once the removal has been published.
    return UserRemoved.of(aggregateId());
  }
}
