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

import java.time.LocalDate;
import java.util.*;
import org.factcast.core.spec.FactSpec;
import org.factcast.example.petclinic.events.*;
import org.factcast.example.petclinic.service.views.VisitView;
import org.factcast.factus.Handler;
import org.factcast.factus.projection.LocalManagedProjection;

public final class VisitHistory extends LocalManagedProjection {
  private final UUID petId;
  private final Map<UUID, VisitView> visits = new HashMap<>();

  public VisitHistory() {
    this.petId = null;
  }

  public VisitHistory(UUID petId) {
    this.petId = petId;
  }

  // Load only this pet's visits, including bookings made under a previous owner.
  @Override
  public Collection<FactSpec> postprocess(Collection<FactSpec> specs) {
    if (petId == null) {
      return specs;
    }
    return specs.stream().map(spec -> spec.aggIdProperty("petId", petId)).toList();
  }

  public Optional<VisitView> find(UUID id) {
    return Optional.ofNullable(visits.get(id));
  }

  public List<VisitView> visits() {
    return visits.values().stream().sorted(Comparator.comparing(VisitView::visitDate)).toList();
  }

  @Handler
  private void apply(VisitBookedV1 e) {
    visits.put(
        e.visitId(),
        new VisitView(e.visitId(), e.petId(), e.description(), List.of(e.visitDate()), null, null));
  }

  @Handler
  private void apply(VisitRescheduledV1 e) {
    var visit = visits.get(e.visitId());
    updateDetails(visit, visit.description(), appendDate(visit, e.newVisitDate()));
  }

  @Handler
  private void apply(VisitCancelledV1 e) {
    var visit = visits.get(e.visitId());
    visits.put(
        e.visitId(),
        new VisitView(
            e.visitId(),
            visit.petId(),
            visit.description(),
            visit.scheduledDates(),
            e.cancelledOn(),
            visit.completedOn()));
  }

  @Handler
  private void apply(VisitCompletedV1 e) {
    var visit = visits.get(e.visitId());
    visits.put(
        e.visitId(),
        new VisitView(
            e.visitId(),
            visit.petId(),
            visit.description(),
            visit.scheduledDates(),
            visit.cancelledOn(),
            e.completedOn()));
  }

  @Handler
  private void apply(VisitDeletedV1 e) {
    visits.remove(e.visitId());
  }

  @Handler
  private void apply(VisitDetailsChangedV1 e) {
    var visit = visits.get(e.visitId());
    var dates =
        visit.visitDate().equals(e.visitDate())
            ? visit.scheduledDates()
            : appendDate(visit, e.visitDate());
    updateDetails(visit, e.description(), dates);
  }

  private static List<LocalDate> appendDate(VisitView visit, LocalDate date) {
    var dates = new ArrayList<>(visit.scheduledDates());
    dates.add(date);
    return dates;
  }

  private void updateDetails(VisitView visit, String description, List<LocalDate> dates) {
    visits.put(
        visit.visitId(),
        new VisitView(
            visit.visitId(),
            visit.petId(),
            description,
            dates,
            visit.cancelledOn(),
            visit.completedOn()));
  }
}
