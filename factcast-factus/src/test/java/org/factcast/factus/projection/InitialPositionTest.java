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
package org.factcast.factus.projection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class InitialPositionTest {

  @Test
  void fromScratch() {
    InitialPosition position = InitialPosition.fromScratch();

    assertThat(position.mode()).isEqualTo(InitialPosition.Mode.FROM_SCRATCH);
    assertThat(position.factId()).isNull();
  }

  @Test
  void fromNow() {
    InitialPosition position = InitialPosition.fromNow();

    assertThat(position.mode()).isEqualTo(InitialPosition.Mode.FROM_NOW);
    assertThat(position.factId()).isNull();
  }

  @Test
  void fromExclusive() {
    UUID factId = UUID.fromString("00000000-0000-0000-0000-000000000001");

    InitialPosition position = InitialPosition.fromExclusive(factId);

    assertThat(position.mode()).isEqualTo(InitialPosition.Mode.FROM_FACT_ID);
    assertThat(position.factId()).isEqualTo(factId);
  }

  @Test
  void fromExclusiveRejectsNullFactId() {
    assertThatNullPointerException().isThrownBy(() -> InitialPosition.fromExclusive(null));
  }
}
