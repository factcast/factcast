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
package org.factcast.store;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import javax.sql.DataSource;
import org.springframework.util.ReflectionUtils;

/**
 * Closes the pool behind a wrapping {@link DataSource} bean.
 *
 * <p>Spring infers a bean's destroy method from the bean itself, so a wrapper must close its
 * delegate or the pool stays open on shutdown. Pools such as Tomcat JDBC have a public {@code
 * close()} without implementing {@link AutoCloseable}, so this follows Spring's own inference:
 * {@code close()}, then {@code shutdown()}.
 */
final class PoolClosing {
  private PoolClosing() {}

  static void close(DataSource target) throws Exception {
    if (target instanceof AutoCloseable closeable) {
      closeable.close();
      return;
    }
    if (target == null) return;
    for (String name : new String[] {"close", "shutdown"}) {
      Method method = ReflectionUtils.findMethod(target.getClass(), name);
      if (method != null && Modifier.isPublic(method.getModifiers())) {
        try {
          method.invoke(target);
        } catch (InvocationTargetException e) {
          throw e.getCause() instanceof Exception cause ? cause : e;
        }
        return;
      }
    }
  }
}
