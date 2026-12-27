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

import javax.annotation.Nonnull;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * The dedicated database that holds CryptoShred keys only.
 *
 * <p>A separate type keeps it from being mistaken for the fact database or its {@link
 * OffloadDataSource} replica. The bean is registered as a fallback, so plain {@code DataSource}
 * injection keeps resolving to the fact database; inject the key database by this type.
 */
public class CryptoKeyDataSource extends DelegatingDataSource implements AutoCloseable {

  public CryptoKeyDataSource(@Nonnull DataSource delegate) {
    super(delegate);
  }

  /** Closes the delegate's connection pool, which Spring would otherwise leave open on shutdown. */
  @Override
  public void close() throws Exception {
    PoolClosing.close(getTargetDataSource());
  }
}
