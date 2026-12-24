/*
 * Copyright © 2017-2020 factcast.org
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
package org.factcast.factus.shred;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.NonNull;

public class CryptoSubjectId {

  private Supplier<UUID> supplier;
  private UUID id;

  private CryptoSubjectId(Supplier<UUID> supplier) {
    this.supplier = supplier;
  }

  public static CryptoSubjectId of(@NonNull Supplier<UUID> supplier) {
    return new CryptoSubjectId(supplier);
  }

  public synchronized UUID getId() {
    if (id == null) {
      // Key lookup and the serialized envelope must always refer to the same owner.
      id = Objects.requireNonNull(supplier.get());
      supplier = null; // Release any event captured by the supplier after successful resolution.
    }
    return id;
  }

  public static CryptoSubjectId of(@NonNull UUID id) {
    return of(() -> id);
  }

  @Override
  public boolean equals(final Object o) {
    if (o == this) {
      return true;
    }
    if (!(o instanceof CryptoSubjectId)) {
      return false;
    }
    final CryptoSubjectId other = (CryptoSubjectId) o;
    return Objects.equals(this.getId(), other.getId());
  }

  @Override
  public int hashCode() {
    return getId().hashCode();
  }

  @Override
  public String toString() {
    // Object.toString() would call hashCode() and resolve the owner prematurely.
    return "CryptoSubjectId[redacted]";
  }
}
