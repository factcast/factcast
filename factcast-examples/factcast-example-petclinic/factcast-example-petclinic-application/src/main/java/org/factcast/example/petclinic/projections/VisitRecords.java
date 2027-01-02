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
import org.factcast.example.petclinic.events.*;
import org.factcast.example.petclinic.service.views.VisitView;

// VisitIndex and VisitHistory apply the same events to independent sets of visit records.
final class VisitRecords {
  private final Map<UUID, VisitView> visits;

  VisitRecords(Map<UUID, VisitView> visits) {
    this.visits = visits;
  }

  Optional<VisitView> find(UUID id) {
    return Optional.ofNullable(visits.get(id));
  }

  List<VisitView> byDate() {
    return visits.values().stream()
        .sorted(Comparator.comparing(VisitView::visitDate).thenComparing(VisitView::visitId))
        .toList();
  }

  void apply(VisitBookedV1 e) {
    visits.put(
        e.visitId(),
        new VisitView(e.visitId(), e.petId(), e.description(), List.of(e.visitDate()), null, null));
  }

  void apply(VisitDescriptionChangedV1 e) {
    var visit = visits.get(e.visitId());
    visits.put(
        e.visitId(),
        new VisitView(
            e.visitId(),
            visit.petId(),
            e.description(),
            visit.scheduledDates(),
            visit.cancelledOn(),
            visit.completedOn()));
  }

  void apply(VisitRescheduledV1 e) {
    var visit = visits.get(e.visitId());
    var dates = new ArrayList<>(visit.scheduledDates());
    dates.add(e.newVisitDate());
    updateSchedule(visit, dates, null, null);
  }

  void apply(VisitCancelledV1 e) {
    var visit = visits.get(e.visitId());
    updateSchedule(visit, visit.scheduledDates(), e.cancelledOn(), null);
  }

  void apply(VisitCompletedV1 e) {
    var visit = visits.get(e.visitId());
    updateSchedule(visit, visit.scheduledDates(), null, e.completedOn());
  }

  void apply(VisitDeletedV1 e) {
    visits.remove(e.visitId());
  }

  private void updateSchedule(
      VisitView visit, List<LocalDate> dates, LocalDate cancelledOn, LocalDate completedOn) {
    visits.put(
        visit.visitId(),
        new VisitView(
            visit.visitId(), visit.petId(), visit.description(), dates, cancelledOn, completedOn));
  }
}
