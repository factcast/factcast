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

import jakarta.annotation.Nullable;
import java.util.UUID;
import lombok.NonNull;
import lombok.Value;

@Value
public class InitialPosition {
  Mode mode;
  @Nullable UUID factId;

  private InitialPosition(Mode mode, @Nullable UUID factId) {
    this.mode = mode;
    this.factId = factId;
  }

  /** Consume all matching events from scratch, when no saved FactStreamPosition exists. */
  public static InitialPosition fromScratch() {
    return new InitialPosition(Mode.FROM_SCRATCH, null);
  }

  /**
   * Consume after the approximate current latest serial and stores the initial FactStreamPosition
   * up to it (if supported). Without a saved FactStreamPosition, each new initialization starts
   * from the new latest serial and can skip intervening events.
   */
  public static InitialPosition fromNowOn() {
    return new InitialPosition(Mode.FROM_NOW, null);
  }

  /**
   * Consume starting from the <b>exclusive</b> serial of the given factId, when no saved
   * FactStreamPosition exists. Note that if the given factId does not exist in the event store, the
   * subscription will start from scratch instead.
   */
  public static InitialPosition from(@NonNull UUID factIdExclusive) {
    return new InitialPosition(Mode.FROM_FACT_ID, factIdExclusive);
  }

  public enum Mode {
    FROM_SCRATCH,
    FROM_NOW,
    FROM_FACT_ID
  }
}
