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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import org.factcast.core.Fact;
import org.factcast.core.FactCast;
import org.factcast.core.spec.FactSpec;
import org.factcast.core.subscription.SubscriptionRequest;
import org.factcast.example.petclinic.PetClinicTestApplication;
import org.factcast.example.petclinic.events.UserCreatedV1;
import org.factcast.example.petclinic.projections.UserIndex;
import org.factcast.example.petclinic.service.PetClinicCommands;
import org.factcast.factus.Factus;
import org.factcast.factus.lock.LockedOperationAbortedException;
import org.factcast.factus.lock.RetryableTransaction;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("integration")
class OnSuccessExampleTest {
  @Test
  void onlyTheSuccessfulAttemptConfirmsRegistration() {
    try (var clinic = PetClinicTestApplication.start(Duration.ofSeconds(30))) {
      var factus = clinic.getBean(Factus.class);
      var commands = clinic.getBean(PetClinicCommands.class);
      // tag::on-success[]
      var robin = UserCreatedV1.builder().userId(UUID.randomUUID()).username("robin").build();
      var attempts = new AtomicInteger();
      var confirmations = new ArrayList<Integer>();

      BiConsumer<UserIndex, RetryableTransaction> register =
          (users, tx) -> {
            int attempt = attempts.incrementAndGet();
            // Register before validation so the test can also show that abort skips this callback.
            tx.onSuccess(() -> confirmations.add(attempt));
            if (users.contains(robin.username())) tx.abort("Username already exists");
            tx.publish(robin);

            // Let a competing request change the index before the first conditional write.
            if (attempt == 1) {
              CompletableFuture.runAsync(() -> commands.createUser("jamie"))
                  .orTimeout(10, TimeUnit.SECONDS)
                  .join();
            }
          };

      factus.withLockOn(UserIndex.class).attempt(register);
      assertThat(attempts).hasValue(2);
      assertThat(confirmations).containsExactly(2);

      // Submitting the same request again aborts without another confirmation.
      assertThatThrownBy(() -> factus.withLockOn(UserIndex.class).attempt(register))
          .isInstanceOf(LockedOperationAbortedException.class)
          .hasRootCauseMessage("Username already exists");
      assertThat(confirmations).containsExactly(2);
      // end::on-success[]

      var registrations = new ArrayList<Fact>();
      var spec = FactSpec.from(UserCreatedV1.class).aggId(robin.userId());
      clinic
          .getBean(FactCast.class)
          .subscribe(SubscriptionRequest.catchup(spec).fromScratch(), registrations::add)
          .awaitComplete();
      assertThat(registrations).hasSize(1);
    }
  }
}
