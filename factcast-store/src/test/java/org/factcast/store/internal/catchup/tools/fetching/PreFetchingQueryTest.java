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
package org.factcast.store.internal.catchup.tools.fetching;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.quality.Strictness;

@ExtendWith(MockitoExtension.class)
class PreFetchingQueryTest {

  @Mock private PreparedStatement ps;
  @Mock private Connection connection;
  @Mock private FetchingQuery.RowProcessor rowProcessor;

  private ExecutorService executor;
  private PreFetchingQuery underTest;

  @BeforeEach
  void setup() {
    executor = Executors.newCachedThreadPool();
    underTest = new PreFetchingQuery(executor);
  }

  @AfterEach
  void tearDown() {
    executor.shutdownNow();
  }

  @Test
  void failsIfAutoCommitEnabled() throws SQLException {
    when(ps.getConnection()).thenReturn(connection);
    when(connection.getAutoCommit()).thenReturn(true);

    assertThatThrownBy(() -> underTest.executeAndProcess(ps, rowProcessor))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void failsIfFetchSizeZero() throws SQLException {
    when(ps.getConnection()).thenReturn(connection);
    when(connection.getAutoCommit()).thenReturn(false);
    when(ps.getFetchSize()).thenReturn(0);

    assertThatThrownBy(() -> underTest.executeAndProcess(ps, rowProcessor))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void processesAllRowsOfASinglePage() throws Exception {
    FakeResultSet rs = prepare(10, 1);
    List<Object> seen = recordRows();

    int rows = underTest.executeAndProcess(ps, rowProcessor);

    assertThat(rows).isEqualTo(1);
    assertThat(seen).containsExactly("row-1");
    assertCleanShutdown(rs);
  }

  @Test
  void processesAllRowsAcrossManyPagesAndTerminatesProducer() throws Exception {
    // fetch size 4 -> pages of 2 rows, so 7 rows span 4 pages
    FakeResultSet rs = prepare(4, 7);
    List<Object> seen = recordRows();

    int rows = underTest.executeAndProcess(ps, rowProcessor);

    assertThat(rows).isEqualTo(7);
    assertThat(seen).containsExactly("row-1", "row-2", "row-3", "row-4", "row-5", "row-6", "row-7");
    assertCleanShutdown(rs);
  }

  @Test
  void processesEmptyResultAndTerminatesProducer() throws Exception {
    FakeResultSet rs = prepare(4, 0);

    int rows = underTest.executeAndProcess(ps, rowProcessor);

    assertThat(rows).isZero();
    verifyNoInteractions(rowProcessor);
    assertCleanShutdown(rs);
  }

  @Test
  void terminatesProducerWhenConsumerFails() throws Exception {
    // plenty of rows left, so that the producer is busy filling the queue when the consumer fails
    FakeResultSet rs = prepare(4, 1000);
    doThrow(new IllegalStateException("subscription gone")).when(rowProcessor).process(any());

    assertThatThrownBy(() -> underTest.executeAndProcess(ps, rowProcessor))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("subscription gone");

    assertCleanShutdown(rs);
  }

  @Test
  void terminatesProducerWhenConsumerFailsLater() throws Exception {
    FakeResultSet rs = prepare(4, 1000);
    AtomicInteger count = new AtomicInteger();
    doAnswer(
            i -> {
              if (count.incrementAndGet() == 5) throw new SQLException("boom");
              return null;
            })
        .when(rowProcessor)
        .process(any());

    assertThatThrownBy(() -> underTest.executeAndProcess(ps, rowProcessor))
        .isInstanceOf(SQLException.class)
        .hasMessage("boom");

    assertCleanShutdown(rs);
  }

  @Test
  void propagatesProducerExceptionAndTerminatesProducer() throws Exception {
    FakeResultSet rs = prepare(4, 3);
    rs.failOnMetaData = new SQLException("DB error");

    assertThatThrownBy(() -> underTest.executeAndProcess(ps, rowProcessor))
        .isInstanceOf(SQLException.class)
        .hasMessage("DB error");

    assertCleanShutdown(rs);
  }

  @Test
  void doesNotStartProducerIfCallbackFails() throws Exception {
    FakeResultSet rs = prepare(4, 3);

    assertThatThrownBy(
            () ->
                underTest.executeAndProcess(
                    ps,
                    rowProcessor,
                    () -> {
                      throw new IllegalStateException("callback");
                    }))
        .isInstanceOf(IllegalStateException.class);

    verifyNoInteractions(rowProcessor);
    assertCleanShutdown(rs);
  }

  private List<Object> recordRows() throws SQLException {
    List<Object> seen = new CopyOnWriteArrayList<>();
    doAnswer(i -> seen.add(i.getArgument(0, ResultSet.class).getObject(1)))
        .when(rowProcessor)
        .process(any());
    return seen;
  }

  /**
   * Asserts that the producer has terminated (no thread left blocked on the hand-over queue), the
   * ResultSet was closed, and it was not used by the producer after it was closed.
   */
  private void assertCleanShutdown(FakeResultSet rs) throws InterruptedException {
    executor.shutdown();
    assertThat(executor.awaitTermination(2, TimeUnit.SECONDS))
        .as("producer thread must have terminated")
        .isTrue();
    assertThat(rs.closed).as("ResultSet must be closed").isTrue();
    assertThat(rs.usedAfterClose).as("ResultSet must not be used after close").isFalse();
  }

  private FakeResultSet prepare(int fetchSize, int numberOfRows) throws SQLException {
    FakeResultSet rs = new FakeResultSet(numberOfRows);
    when(ps.getConnection()).thenReturn(connection);
    when(connection.getAutoCommit()).thenReturn(false);
    AtomicInteger currentFetchSize = new AtomicInteger(fetchSize);
    when(ps.getFetchSize()).thenAnswer(i -> currentFetchSize.get());
    doAnswer(
            i -> {
              currentFetchSize.set(i.getArgument(0));
              return null;
            })
        .when(ps)
        .setFetchSize(anyInt());
    ResultSet resultSet = rs.mock(currentFetchSize);
    when(ps.executeQuery()).thenReturn(resultSet);
    return rs;
  }

  /**
   * Mimics a pgjdbc ResultSet: one VARCHAR column; not closed when exhausted; throws when used
   * after close; closing takes a moment (closing a cursor-based ResultSet is a roundtrip to the
   * database), which gives a concurrent producer the chance to run ahead.
   */
  static class FakeResultSet {
    final int numberOfRows;
    volatile int cursor = 0;
    volatile boolean closed = false;
    volatile boolean usedAfterClose = false;
    volatile SQLException failOnMetaData;

    FakeResultSet(int numberOfRows) {
      this.numberOfRows = numberOfRows;
    }

    ResultSet mock(AtomicInteger fetchSize) throws SQLException {
      ResultSet rs =
          org.mockito.Mockito.mock(ResultSet.class, withSettings().strictness(Strictness.LENIENT));
      ResultSetMetaData md =
          org.mockito.Mockito.mock(
              ResultSetMetaData.class, withSettings().strictness(Strictness.LENIENT));
      when(md.getColumnCount()).thenReturn(1);
      when(md.getColumnName(1)).thenReturn("id");
      when(md.getColumnLabel(1)).thenReturn("id");
      when(md.getColumnType(1)).thenReturn(Types.VARCHAR);
      when(md.getColumnTypeName(1)).thenReturn("VARCHAR");
      when(md.isNullable(1)).thenReturn(ResultSetMetaData.columnNullable);

      when(rs.getFetchSize()).thenAnswer(i -> fetchSize.get());
      when(rs.getMetaData())
          .thenAnswer(
              i -> {
                checkOpen();
                if (failOnMetaData != null) throw failOnMetaData;
                return md;
              });
      when(rs.next())
          .thenAnswer(
              i -> {
                checkOpen();
                if (cursor >= numberOfRows) return false;
                cursor++;
                return true;
              });
      when(rs.getObject(1))
          .thenAnswer(
              i -> {
                checkOpen();
                return "row-" + cursor;
              });
      when(rs.isClosed()).thenAnswer(i -> closed);
      doAnswer(
              i -> {
                Thread.sleep(50);
                closed = true;
                return null;
              })
          .when(rs)
          .close();
      return rs;
    }

    private void checkOpen() throws SQLException {
      if (closed) {
        usedAfterClose = true;
        throw new SQLException("This ResultSet is closed.");
      }
    }
  }
}
