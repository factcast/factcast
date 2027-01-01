/*
 * Copyright © 2017-2022 factcast.org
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.*;
import org.factcast.factus.Factus;
import org.factcast.factus.lock.LockedOperationAbortedException;
import org.factcast.itests.docexample.factus.event.UserAdded;
import org.factcast.itests.docexample.factus.event.UserRemoved;
import org.factcast.test.AbstractFactCastIntegrationTest;
import org.factcast.test.FactcastTestConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
@FactcastTestConfig(configDir = "./server-config/novalidation")
public class UserEmailsFactusProjectionITest extends AbstractFactCastIntegrationTest {

  @Autowired Factus factus;

  UserEmailsFactusProjection uut = new UserEmailsFactusProjection();

  @Test
  void aUserCanOnlyBeRemovedOnce() {
    UUID pinky = UUID.randomUUID();
    UUID brain = UUID.randomUUID();
    factus.publish(UserAdded.of(pinky, "pinky@example.org"));
    factus.publish(UserAdded.of(brain, "brain@example.org"));
    factus.update(uut);
    assertThat(uut.getEmails()).containsExactlyInAnyOrder("pinky@example.org", "brain@example.org");

    removeUser(pinky);
    factus.update(uut);
    assertThat(uut.getEmails()).containsExactly("brain@example.org");
    assertThatThrownBy(() -> removeUser(pinky))
        .isInstanceOf(LockedOperationAbortedException.class)
        .hasRootCauseMessage("User already removed");

    UserEmailsFactusProjection rebuilt = new UserEmailsFactusProjection();
    factus.update(rebuilt);
    assertThat(rebuilt.getEmails()).isEqualTo(uut.getEmails());
  }

  private void removeUser(UUID userId) {
    factus
        .withLockOn(UserAccount.class, userId)
        .attempt((account, tx) -> tx.publish(account.remove()));
  }

  @Test
  void projectionHandlesUserAddedEvent() {
    UserAdded userAdded = UserAdded.of(UUID.randomUUID(), "user@bar.com");
    factus.publish(userAdded);
    factus.update(uut);

    Set<String> emails = uut.getEmails();
    assertThat(emails).hasSize(1).containsExactly("user@bar.com");
  }

  @Test
  void projectionHandlesUserAddedAndUserRemovedEvents() {
    UUID userId1 = UUID.randomUUID();
    UUID userId2 = UUID.randomUUID();
    factus.publish(
        List.of(
            UserAdded.of(userId1, "user1@bar.com"),
            UserAdded.of(userId2, "user2@bar.com"),
            UserRemoved.of(userId2)));

    factus.update(uut);

    Set<String> emails = uut.getEmails();
    assertThat(emails).hasSize(1).containsExactly("user1@bar.com");
  }
}
