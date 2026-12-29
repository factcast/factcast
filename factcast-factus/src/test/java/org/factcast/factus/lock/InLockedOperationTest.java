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
package org.factcast.factus.lock;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledForJreRange;
import org.junit.jupiter.api.condition.JRE;

class InLockedOperationTest {

  @Test
  @EnabledForJreRange(min = JRE.JAVA_25)
  void bindsScopedValueOnlyDuringCall() {
    assertFalse(InLockedOperation.isScopedValueBound());
    assertTrue(
        InLockedOperation.call(InLockedOperation::isScopedValueBound),
        "Expected a ScopedValue binding on JDK 25 or later");
    assertFalse(InLockedOperation.isScopedValueBound());
  }

  @Test
  void restoresOuterGuardAfterNestedFailure() {
    var failure = new IllegalArgumentException();
    var result =
        InLockedOperation.call(
            () -> {
              assertSame(
                  failure,
                  assertThrows(
                      IllegalArgumentException.class,
                      () ->
                          InLockedOperation.call(
                              () -> {
                                throw failure;
                              })));
              assertGuarded();
              return "done";
            });

    assertEquals("done", result);
    InLockedOperation.assertNotInLockedOperation();
  }

  @Test
  void clearsGuardAfterFailure() {
    var failure = new IllegalStateException("failed");
    var thrown =
        assertThrows(
            IllegalStateException.class,
            () ->
                InLockedOperation.call(
                    () -> {
                      assertGuarded();
                      throw failure;
                    }));

    assertSame(failure, thrown);
    InLockedOperation.assertNotInLockedOperation();
  }

  @Test
  @EnabledForJreRange(min = JRE.JAVA_21)
  void guardsVirtualThreadDuringCall() throws Exception {
    var task =
        new FutureTask<Void>(
            () -> {
              InLockedOperation.assertNotInLockedOperation();
              InLockedOperation.call(
                  () -> {
                    assertGuarded();
                    assertEquals(
                        Runtime.version().feature() >= 25, InLockedOperation.isScopedValueBound());
                    return null;
                  });
              InLockedOperation.assertNotInLockedOperation();
              return null;
            });
    // The test sources also target Java 17.
    Thread.class.getMethod("startVirtualThread", Runnable.class).invoke(null, task);
    task.get(10, TimeUnit.SECONDS);
  }

  private static void assertGuarded() {
    assertThrows(IllegalStateException.class, InLockedOperation::assertNotInLockedOperation);
  }
}
