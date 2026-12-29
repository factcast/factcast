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

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.function.Supplier;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;

/**
 * Prevents direct Factus publication while a locked operation must publish through its transaction.
 */
@Slf4j
public final class InLockedOperation {
  private static final ThreadLocalScope LOCAL = new ThreadLocalScope();
  private static final OperationScope SCOPE = createScope();
  private static volatile boolean manualScopeUsed;

  private InLockedOperation() {}

  public static <T> T call(Supplier<T> operation) {
    return SCOPE.call(operation);
  }

  /**
   * @deprecated Use {@link #call(Supplier)} to restore the previous scope automatically.
   */
  @Deprecated
  public static void enterLockedOperation() {
    LOCAL.enter();
    manualScopeUsed = true;
  }

  /**
   * @deprecated Use {@link #call(Supplier)} instead of manually entering and exiting.
   */
  @Deprecated
  public static void exitLockedOperation() {
    LOCAL.exit();
  }

  public static void assertNotInLockedOperation() {
    // Only consult the legacy thread-local on newer JDKs if a caller still uses manual entry.
    if (SCOPE.active() || (manualScopeUsed && LOCAL.active())) {
      throw new IllegalStateException(
          "Currently within locked operation 'Locked.attempt(...)', hence this operation is not"
              + " allowed");
    }
  }

  private static OperationScope createScope() {
    // ScopedValue exists as a preview API on 21–24. Only use the final API.
    if (Runtime.version().feature() >= 25) {
      try {
        return new ScopedValueScope();
      } catch (ReflectiveOperationException e) {
        log.warn("ScopedValue is unavailable, falling back to ThreadLocal", e);
      }
    }
    return LOCAL;
  }

  private interface OperationScope {
    boolean active();

    <T> T call(Supplier<T> operation);
  }

  private static final class ThreadLocalScope implements OperationScope {
    private final ThreadLocal<Integer> depth = ThreadLocal.withInitial(() -> 0);

    @Override
    public boolean active() {
      return depth.get() > 0;
    }

    private void enter() {
      depth.set(depth.get() + 1);
    }

    private void exit() {
      int remaining = depth.get() - 1;
      if (remaining > 0) {
        depth.set(remaining);
      } else {
        depth.remove();
      }
    }

    @Override
    public <T> T call(Supplier<T> operation) {
      enter();
      try {
        return operation.get();
      } finally {
        exit();
      }
    }
  }

  private static final class ScopedValueScope implements OperationScope {
    private final MethodHandle isBound;
    private final MethodHandle run;

    // Resolve the public API once so Factus can still compile with --release 17.
    private ScopedValueScope() throws ReflectiveOperationException {
      var type = Class.forName("java.lang.ScopedValue");
      var key = type.getMethod("newInstance").invoke(null);
      var carrier = type.getMethod("where", type, Object.class).invoke(null, key, true);
      var lookup = MethodHandles.publicLookup();
      isBound = lookup.unreflect(type.getMethod("isBound")).bindTo(key);
      run = lookup.unreflect(carrier.getClass().getMethod("run", Runnable.class)).bindTo(carrier);
    }

    @Override
    @SneakyThrows
    public boolean active() {
      return (boolean) isBound.invokeExact();
    }

    @Override
    @SneakyThrows
    public <T> T call(Supplier<T> operation) {
      // Carrier.run accepts a standard Runnable. Carrier.call requires the JDK 25 CallableOp.
      class Task implements Runnable {
        T result;

        @Override
        public void run() {
          result = operation.get();
        }
      }
      var task = new Task();
      run.invokeExact((Runnable) task);
      return task.result;
    }
  }
}
