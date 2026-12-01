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

  public static InitialPosition fromNow() {
    return new InitialPosition(Mode.FROM_NOW, null);
  }

  public static InitialPosition fromScratch() {
    return new InitialPosition(Mode.FROM_SCRATCH, null);
  }

  public static InitialPosition from(@NonNull UUID factId) {
    return new InitialPosition(Mode.FROM_FACT_ID, factId);
  }

  public enum Mode {
    FROM_SCRATCH,
    FROM_NOW,
    FROM_FACT_ID
  }
}
