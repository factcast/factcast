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
package org.factcast.store.internal;

import java.lang.reflect.Method;
import java.util.Objects;
import lombok.experimental.UtilityClass;
import org.aopalliance.intercept.MethodInterceptor;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.core.store.ReadOnlyKeyStoreException;
import org.springframework.aop.framework.ProxyFactory;

@UtilityClass
class ReadOnlyCryptoKeyStore {

  static CryptoKeyStore wrap(CryptoKeyStore store) {
    // Preserve the store's other interfaces, including Spring lifecycle callbacks.
    var factory = new ProxyFactory(store);
    factory.setOpaque(true);
    factory.addAdvice(
        (MethodInterceptor)
            invocation -> {
              if (!isGetOrCreate(invocation.getMethod())) return invocation.proceed();

              // Never call the writer, even after a successful lookup. The key may be deleted.
              var id = (CryptoKeyId) Objects.requireNonNull(invocation.getArguments()[0], "id");
              return store.findKeyFor(id).orElseThrow(ReadOnlyKeyStoreException::new);
            });
    return (CryptoKeyStore) factory.getProxy(store.getClass().getClassLoader());
  }

  private static boolean isGetOrCreate(Method method) {
    // Match redeclarations on subinterfaces without intercepting unrelated overloads.
    return method.getName().equals("getOrCreateKeyFor")
        && method.getParameterCount() == 1
        && method.getParameterTypes()[0] == CryptoKeyId.class;
  }
}
