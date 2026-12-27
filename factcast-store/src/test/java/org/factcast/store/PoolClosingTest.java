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

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import java.io.Closeable;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class PoolClosingTest {

  interface PooledDataSource extends DataSource, Closeable {}

  // Like Tomcat JDBC: a public close() without implementing AutoCloseable.
  abstract static class CloseByConvention implements DataSource {
    public abstract void close() throws SQLException;
  }

  abstract static class ShutdownByConvention implements DataSource {
    public abstract void shutdown();
  }

  @Test
  void closesAnAutoCloseableDelegate() throws Exception {
    var pool = mock(PooledDataSource.class);

    PoolClosing.close(pool);

    verify(pool).close();
  }

  @Test
  void closesADelegateWithAPublicCloseMethod() throws Exception {
    var pool = mock(CloseByConvention.class);

    PoolClosing.close(pool);

    verify(pool).close();
  }

  @Test
  void shutsDownADelegateWithAPublicShutdownMethod() throws Exception {
    var pool = mock(ShutdownByConvention.class);

    PoolClosing.close(pool);

    verify(pool).shutdown();
  }

  @Test
  void propagatesTheDelegatesCloseFailure() throws Exception {
    var pool = mock(CloseByConvention.class);
    var failure = new SQLException("cannot close");
    doThrow(failure).when(pool).close();

    assertThatThrownBy(() -> PoolClosing.close(pool)).isSameAs(failure);
  }

  @Test
  void ignoresADelegateWithoutCloseOrShutdown() {
    var plain = mock(DataSource.class);

    assertThatNoException().isThrownBy(() -> PoolClosing.close(plain));
    verifyNoInteractions(plain);
  }

  @Test
  void ignoresAMissingDelegate() {
    assertThatNoException().isThrownBy(() -> PoolClosing.close(null));
  }

  @Test
  void bothWrappersCloseTheirPool() throws Exception {
    var keys = mock(PooledDataSource.class);
    var replica = mock(PooledDataSource.class);

    new CryptoKeyDataSource(keys).close();
    new OffloadDataSource(replica).close();

    verify(keys).close();
    verify(replica).close();
  }
}
