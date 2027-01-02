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
package org.factcast.example.petclinic.examples;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.factcast.core.Fact;
import org.factcast.core.FactStreamPosition;
import org.factcast.core.util.FactCastJson;
import org.factcast.example.petclinic.events.PetRegisteredV1;
import org.factcast.factus.Handler;
import org.factcast.factus.HandlerFor;
import org.factcast.factus.event.DefaultEventSerializer;
import org.factcast.factus.projection.LocalManagedProjection;
import org.factcast.factus.projection.parameter.HandlerParameterContributors;
import org.factcast.factus.projector.DefaultProjectorFactory;
import org.junit.jupiter.api.Test;

class HandlerParametersExampleTest {
  // tag::registration-index[]
  static class RegistrationIndex extends LocalManagedProjection {
    private record Registration(UUID factId, long serial) {}

    private final Map<UUID, Registration> registrationsByPet = new HashMap<>();

    @Handler
    private void apply(PetRegisteredV1 event, UUID factId, FactStreamPosition position) {
      registrationsByPet.put(event.petId(), new Registration(factId, position.serial()));
    }
  }

  // end::registration-index[]
  // tag::registration-payloads[]
  static class RegistrationPayloads extends LocalManagedProjection {
    private final Map<UUID, String> payloadsByFactId = new HashMap<>();

    @HandlerFor(ns = "petclinic", type = "PetRegistered", version = 1)
    private void apply(Fact fact, UUID factId) {
      payloadsByFactId.put(factId, fact.jsonPayload());
    }
  }

  // end::registration-payloads[]
  @Test
  void bothProjectionsReceiveTheSameRegistrationFact() {
    var petId = UUID.randomUUID();
    var event =
        new PetRegisteredV1(
            UUID.randomUUID(), petId, "Max", LocalDate.of(2020, 2, 29), UUID.randomUUID());
    var fact = Fact.buildFrom(event).serial(42).build();

    var factory =
        new DefaultProjectorFactory(
            new DefaultEventSerializer(FactCastJson.mapper()), new HandlerParameterContributors());
    var index = new RegistrationIndex();
    var payloads = new RegistrationPayloads();
    factory.create(index).apply(List.of(fact));
    factory.create(payloads).apply(List.of(fact));

    assertThat(index.registrationsByPet)
        .containsEntry(petId, new RegistrationIndex.Registration(fact.id(), 42));
    assertThat(payloads.payloadsByFactId).containsEntry(fact.id(), fact.jsonPayload());
  }
}
