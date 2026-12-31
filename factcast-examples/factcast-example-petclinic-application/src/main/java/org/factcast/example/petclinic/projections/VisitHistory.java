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
import org.factcast.core.spec.FactSpec;
import org.factcast.example.petclinic.events.*;
import org.factcast.example.petclinic.service.views.VisitView;
import org.factcast.factus.Handler;
import org.factcast.factus.projection.LocalManagedProjection;

public final class VisitHistory extends LocalManagedProjection {
  private final VisitRecords records = new VisitRecords(new HashMap<>());
  private final String idProperty;
  private final Set<UUID> ids;

  private VisitHistory(String idProperty, Collection<UUID> ids) {
    this.idProperty = idProperty;
    this.ids = Set.copyOf(ids);
    if (this.ids.isEmpty())
      throw new IllegalArgumentException("Visit history needs at least one ID");
  }

  public static VisitHistory forVisit(UUID visitId) {
    return new VisitHistory("visitId", Set.of(visitId));
  }

  public static VisitHistory forPets(Collection<UUID> petIds) {
    return new VisitHistory("petId", petIds);
  }

  @Override
  public Collection<FactSpec> postprocess(Collection<FactSpec> specs) {
    // Separate specs match any requested ID. Match its role even when a visit has changed owners.
    return specs.stream()
        .flatMap(spec -> ids.stream().map(id -> spec.copy().aggIdProperty(idProperty, id)))
        .toList();
  }

  public Optional<VisitView> find(UUID id) {
    return records.find(id);
  }

  public List<VisitView> visits() {
    return records.byDate();
  }

  @Handler
  private void apply(VisitBookedV1 e) {
    records.apply(e);
  }

  @Handler
  private void apply(VisitRescheduledV1 e) {
    records.apply(e);
  }

  @Handler
  private void apply(VisitCancelledV1 e) {
    records.apply(e);
  }

  @Handler
  private void apply(VisitCompletedV1 e) {
    records.apply(e);
  }

  @Handler
  private void apply(VisitDeletedV1 e) {
    records.apply(e);
  }

  @Handler
  private void apply(VisitDescriptionChangedV1 e) {
    records.apply(e);
  }
}
