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

import jakarta.annotation.PostConstruct;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.factcast.example.petclinic.events.*;
import org.factcast.example.petclinic.service.views.VisitView;
import org.factcast.factus.Factus;
import org.factcast.factus.Handler;
import org.factcast.factus.projection.LocalSubscribedProjection;
import org.springframework.stereotype.Component;

/**
 * Keeps the clinic-wide visit list ready for browsing. A subscribed projection catches up once at
 * startup and then follows new visit events, so opening the list does not replay the clinic's
 * entire visit history.
 *
 * <p>The overview can briefly lag behind a change. When staff open an individual visit, {@link
 * VisitHistory} loads the current details for that visit on demand.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class VisitIndex extends LocalSubscribedProjection {
  private final Factus factus;
  // Factus delivers events in order on one writer thread while requests read immutable visit views.
  private final VisitRecords records = new VisitRecords(new ConcurrentHashMap<>());

  @PostConstruct
  private void subscribe() throws TimeoutException {
    // Catch up once at startup. Factus owns the ongoing subscription and closes it on shutdown.
    factus.subscribeAndBlock(this).awaitCatchup(30_000);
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
