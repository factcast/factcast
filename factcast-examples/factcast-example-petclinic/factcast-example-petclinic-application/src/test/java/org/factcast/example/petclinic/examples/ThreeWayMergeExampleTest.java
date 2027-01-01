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
import java.util.UUID;
import org.factcast.example.petclinic.PetClinicTestApplication;
import org.factcast.example.petclinic.domain.OwnerDetails;
import org.factcast.example.petclinic.projections.aggregates.Owner;
import org.factcast.example.petclinic.service.PetClinicCommands;
import org.factcast.example.petclinic.service.PetClinicQueries;
import org.factcast.factus.Factus;
import org.factcast.factus.lock.LockedOperationAbortedException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("integration")
class ThreeWayMergeExampleTest {
  @Test
  void mergesIndependentEditsAndRejectsCompetingCorrections() {
    try (var clinic = PetClinicTestApplication.start(Duration.ofSeconds(30))) {
      var commands = clinic.getBean(PetClinicCommands.class);
      var queries = clinic.getBean(PetClinicQueries.class);
      var factus = clinic.getBean(Factus.class);
      var original = new OwnerDetails("Pat", "Lee", "1 Oak St", "York", "5551111111");
      UUID ownerId = commands.registerOwner(original);

      // Alice corrects the phone number while Bob saves a move to a new address.
      var alice = new OwnerDetails("Pat", "Lee", "1 Oak St", "York", "5552222222");
      var bob = new OwnerDetails("Pat", "Lee", "2 Elm St", "Leeds", "5551111111");
      commands.editOwner(ownerId, bob);
      saveWithMerge(factus, ownerId, original, alice);

      var merged = new OwnerDetails("Pat", "Lee", "2 Elm St", "Leeds", "5552222222");
      assertThat(queries.ownerDetails(ownerId)).isEqualTo(merged);

      // A third editor saw the original number and proposed a different correction.
      var competing = new OwnerDetails("Pat", "Lee", "1 Oak St", "York", "5553333333");
      assertThatThrownBy(() -> saveWithMerge(factus, ownerId, original, competing))
          .isInstanceOf(LockedOperationAbortedException.class)
          .hasRootCauseMessage("Conflicting edits to telephone");
      assertThat(queries.ownerDetails(ownerId)).isEqualTo(merged);
    }
  }

  private static void saveWithMerge(
      Factus factus, UUID ownerId, OwnerDetails original, OwnerDetails proposed) {
    // Factus reloads the owner on retry. The two values from the form stay fixed.
    factus
        .withLockOn(Owner.class, ownerId)
        .attempt(
            (owner, tx) -> {
              if (owner.deleted()) throw new IllegalStateException("Owner was deleted");
              var current = owner.details();
              var merged = merge(original, proposed, current);
              if (!merged.equals(current)) tx.publish(owner.changeDetails(merged));
            });
  }

  // Group fields that must stay together, such as a street and its city.
  private record Name(String first, String last) {
    Name(OwnerDetails owner) {
      this(owner.firstName(), owner.lastName());
    }
  }

  private record Address(String street, String city) {
    Address(OwnerDetails owner) {
      this(owner.address(), owner.city());
    }
  }

  private static OwnerDetails merge(
      OwnerDetails original, OwnerDetails proposed, OwnerDetails current) {
    var name = merge("name", new Name(original), new Name(proposed), new Name(current));
    var address =
        merge("address", new Address(original), new Address(proposed), new Address(current));
    var phone = merge("telephone", original.telephone(), proposed.telephone(), current.telephone());
    return new OwnerDetails(name.first(), name.last(), address.street(), address.city(), phone);
  }

  private static <T> T merge(String field, T original, T proposed, T current) {
    if (proposed.equals(original)) return current;
    if (current.equals(original) || current.equals(proposed)) return proposed;
    throw new IllegalArgumentException("Conflicting edits to " + field);
  }
}
