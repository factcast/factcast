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
package org.factcast.example.petclinic.eventstore;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import org.factcast.core.Fact;
import org.factcast.example.petclinic.events.PetDetailsChangedV1;
import org.factcast.example.petclinic.events.PetRegisteredV1;
import org.factcast.factus.Factus;
import org.factcast.factus.Handler;
import org.factcast.factus.projection.LocalSubscribedProjection;
import org.factcast.server.ui.plugins.JsonEntryMetaData;
import org.factcast.server.ui.plugins.JsonPayload;
import org.factcast.server.ui.plugins.JsonViewPlugin;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

// tag::pet-name-plugin[]
@Component
@RequiredArgsConstructor
final class PetNamePlugin extends JsonViewPlugin {
  private static final String PET_ID = "$.petId";
  private final Factus factus;
  private final PetNames pets = new PetNames();

  @EventListener(ApplicationReadyEvent.class)
  void subscribe() {
    // Follow name changes independently of the UI query so even a visits-only query shows names.
    factus.subscribe(pets);
  }

  @Override
  protected boolean isReady() {
    return pets.caughtUp;
  }

  @Override
  protected void doHandle(Fact fact, JsonPayload payload, JsonEntryMetaData metadata) {
    if (!"petclinic".equals(fact.ns())) return;

    // A fact may reference several aggregates. Only the payload identifies the pet's role.
    UUID petId = payload.read(PET_ID, UUID.class);
    if (petId == null) return;

    String name = pets.names.get(petId);
    if (name != null) metadata.annotatePayload(PET_ID, name);
  }

  private static final class PetNames extends LocalSubscribedProjection {
    // Keep the last known name even after deletion so historical facts remain readable.
    private final Map<UUID, String> names = new ConcurrentHashMap<>();
    private volatile boolean caughtUp;

    @Override
    public void onCatchup() {
      caughtUp = true;
    }

    @Handler
    private void apply(PetRegisteredV1 event) {
      names.put(event.petId(), event.name());
    }

    @Handler
    private void apply(PetDetailsChangedV1 event) {
      names.put(event.petId(), event.name());
    }
  }
}
// end::pet-name-plugin[]
