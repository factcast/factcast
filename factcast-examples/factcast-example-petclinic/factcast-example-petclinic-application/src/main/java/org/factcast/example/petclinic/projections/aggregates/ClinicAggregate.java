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
import org.factcast.factus.projection.Aggregate;

// Factus can still replay a deleted record. Commands must check whether it is active.
public abstract class ClinicAggregate extends Aggregate {
  @Getter private boolean deleted;

  public final UUID id() {
    return aggregateId();
  }

  protected final void markDeleted() {
    deleted = true;
  }
}
