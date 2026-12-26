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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

public class CryptoSubjectIdTest {
  @Test
  void testNullContracts() {
    assertThrows(NullPointerException.class, () -> CryptoSubjectId.of((UUID) null));

    assertThrows(NullPointerException.class, () -> CryptoSubjectId.of(() -> null).getId());

    CryptoSubjectId.of(UUID.randomUUID());
  }

  @Test
  void formattingDoesNotResolveAnUnassignedOwner() {
    var calls = new AtomicInteger();
    var subject =
        CryptoSubjectId.of(
            () -> {
              calls.incrementAndGet();
              return null;
            });

    assertEquals("CryptoSubjectId[redacted]", String.valueOf(subject));
    assertEquals(0, calls.get());
  }

  @Test
  void formattingRemainsRedactedAfterResolution() {
    var owner = UUID.randomUUID();
    var subject = CryptoSubjectId.of(owner);

    assertEquals(owner, subject.getId());
    assertEquals("CryptoSubjectId[redacted]", subject.toString());
  }

  @Test
  void firstHashCodePinsTheOwnerForEqualityAndSubsequentAccess() {
    var original = UUID.randomUUID();
    var owner = new AtomicReference<>(original);
    var subject = CryptoSubjectId.of(owner::get);

    assertEquals(original.hashCode(), subject.hashCode());
    owner.set(UUID.randomUUID());

    assertEquals(original, subject.getId());
    assertEquals(CryptoSubjectId.of(original), subject);
    assertEquals(original.hashCode(), subject.hashCode());
  }

  @Test
  void failedResolutionsCanBeRetriedUntilTheFirstValidId() {
    var attempts = new AtomicInteger();
    var original = UUID.randomUUID();
    var subject =
        CryptoSubjectId.of(
            () ->
                switch (attempts.incrementAndGet()) {
                  case 1 -> throw new IllegalStateException("Owner not available yet");
                  case 2 -> null;
                  default -> original;
                });

    assertThrows(IllegalStateException.class, subject::getId);
    assertThrows(NullPointerException.class, subject::getId);
    assertEquals(original, subject.getId());
    assertEquals(original, subject.getId());
    assertEquals(3, attempts.get());
  }

  @Test
  void concurrentFirstAccessResolvesTheSupplierOnce() throws Exception {
    var calls = new AtomicInteger();
    var subject = CryptoSubjectId.of(() -> new UUID(0, calls.incrementAndGet()));
    var start = new CyclicBarrier(8);
    var pool = Executors.newFixedThreadPool(8);
    try {
      Callable<UUID> read =
          () -> {
            start.await(5, TimeUnit.SECONDS);
            return subject.getId();
          };
      for (var result : pool.invokeAll(Collections.nCopies(8, read), 10, TimeUnit.SECONDS)) {
        assertEquals(new UUID(0, 1), result.get());
      }
      assertEquals(1, calls.get());
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void equalsHandlesIdentityAndForeignTypesWithoutResolving() {
    var calls = new AtomicInteger();
    var subject = CryptoSubjectId.of(() -> new UUID(0, calls.incrementAndGet()));

    assertEquals(subject, subject);
    assertNotEquals(subject, "not a subject");
    assertNotEquals(null, subject);
    assertEquals(0, calls.get());
  }

  @Test
  void testLaziness() {
    UUID[] uuids = new UUID[1];
    CryptoSubjectId subjectId = CryptoSubjectId.of(() -> uuids[0]);

    UUID uuid = UUID.randomUUID();
    uuids[0] = uuid;

    assertEquals(uuid, subjectId.getId());
  }
}
