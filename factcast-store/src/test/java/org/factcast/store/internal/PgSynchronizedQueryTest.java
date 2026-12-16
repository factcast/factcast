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
package org.factcast.store.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import lombok.SneakyThrows;
import nl.altindag.log.LogCaptor;
import org.assertj.core.api.Assertions;
import org.factcast.core.subscription.FactStreamHorizon;
import org.factcast.core.subscription.SubscriptionImpl;
import org.factcast.core.subscription.SubscriptionRequestTO;
import org.factcast.store.internal.horizon.FactStreamHorizonProvider;
import org.factcast.store.internal.listen.*;
import org.factcast.store.internal.pipeline.*;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.quality.Strictness;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

@ExtendWith(MockitoExtension.class)
class PgSynchronizedQueryTest {

  PgSynchronizedQuery uut;

  final String sql = "SELECT 42";

  @Mock PreparedStatementSetter setter;

  @Mock RowCallbackHandler rowHandler;

  @Mock AtomicLong serialToContinueFrom;

  @Mock PushbackServerPipeline pipeline;
  @Mock PgConnectionSupplier connectionSupplier;

  @Mock FactStreamHorizonProvider horizonProvider;

  private PgSynchronizedQuery queryWithHorizon(long horizonSerial) {
    when(horizonProvider.get()).thenReturn(new FactStreamHorizon(horizonSerial));
    return new PgSynchronizedQuery(
        "test",
        pipeline,
        connectionSupplier,
        sql,
        setter,
        () -> true,
        serialToContinueFrom,
        horizonProvider);
  }

  @SneakyThrows
  @Test
  void testRunWithIndex() {
    SingleConnectionDataSource ds = Mockito.mock(SingleConnectionDataSource.class);
    Connection con = Mockito.mock(Connection.class);
    PreparedStatement p = mock(PreparedStatement.class);

    ArgumentCaptor<List<ConnectionModifier>> cap = ArgumentCaptor.forClass(List.class);
    when(connectionSupplier.getPooledAsSingleDataSource(cap.capture())).thenReturn(ds);
    when(ds.getConnection()).thenReturn(con);
    when(con.prepareStatement(anyString())).thenReturn(p);
    ResultSet rs = Mockito.mock(ResultSet.class);
    when(rs.next()).thenReturn(false);
    when(p.executeQuery()).thenReturn(rs);

    uut = queryWithHorizon(10);

    uut.run(true);

    assertThat(cap.getValue()).doesNotContain(ConnectionModifier.withBitmapScanDisabled());
  }

  @SneakyThrows
  @Test
  void testRunWithoutIndex() {
    SingleConnectionDataSource ds = Mockito.mock(SingleConnectionDataSource.class);
    Connection con = Mockito.mock(Connection.class);
    PreparedStatement p = mock(PreparedStatement.class);

    ArgumentCaptor<List<ConnectionModifier>> cap = ArgumentCaptor.forClass(List.class);
    when(connectionSupplier.getPooledAsSingleDataSource(cap.capture())).thenReturn(ds);
    when(ds.getConnection()).thenReturn(con);
    when(con.prepareStatement(anyString())).thenReturn(p);
    ResultSet rs = Mockito.mock(ResultSet.class);
    when(rs.next()).thenReturn(false);
    when(p.executeQuery()).thenReturn(rs);
    uut = queryWithHorizon(10);
    uut.run(false);
    assertThat(cap.getValue()).contains(ConnectionModifier.withBitmapScanDisabled());
  }

  @Test
  @SneakyThrows
  void test_exception_during_query() {
    uut = queryWithHorizon(10);
    SingleConnectionDataSource ds = Mockito.mock(SingleConnectionDataSource.class);
    Connection con = Mockito.mock(Connection.class);
    PreparedStatement p = mock(PreparedStatement.class);
    DataAccessResourceFailureException exc = new DataAccessResourceFailureException("oh my");

    when(connectionSupplier.getPooledAsSingleDataSource(any(List.class))).thenReturn(ds);
    when(ds.getConnection()).thenReturn(con);
    when(con.prepareStatement(anyString())).thenReturn(p);
    when(p.executeQuery()).thenThrow(exc);

    assertThatThrownBy(() -> uut.run(false))
        // should be thrown unchanged
        .isSameAs(exc);
  }

  @Test
  @SneakyThrows
  void bindsParametersAndFastForwardsAfterSuccessfulFlush() {
    AtomicLong cursor = new AtomicLong(5);
    SingleConnectionDataSource ds = mock(SingleConnectionDataSource.class);
    Connection con = mock(Connection.class);
    PreparedStatement statement = mock(PreparedStatement.class);
    ResultSet rs = mock(ResultSet.class);
    FactStreamHorizon horizon = new FactStreamHorizon(42);
    when(horizonProvider.get()).thenReturn(horizon);
    when(connectionSupplier.getPooledAsSingleDataSource(anyList())).thenReturn(ds);
    when(ds.getConnection()).thenReturn(con);
    when(con.prepareStatement(sql)).thenReturn(statement);
    when(statement.executeQuery()).thenReturn(rs);
    when(rs.next()).thenReturn(false);
    uut =
        new PgSynchronizedQuery(
            "test", pipeline, connectionSupplier, sql, setter, () -> true, cursor, horizonProvider);

    uut.run(false);

    verify(setter).setValues(statement);
    assertThat(cursor).hasValue(42);
    verify(horizonProvider).get();
  }

  @Test
  @SneakyThrows
  void doesNotFastForwardWhenQueryFails() {
    AtomicLong cursor = new AtomicLong(5);
    SingleConnectionDataSource ds = mock(SingleConnectionDataSource.class);
    Connection con = mock(Connection.class);
    PreparedStatement statement = mock(PreparedStatement.class);
    when(horizonProvider.get()).thenReturn(new FactStreamHorizon(42));
    when(connectionSupplier.getPooledAsSingleDataSource(anyList())).thenReturn(ds);
    when(ds.getConnection()).thenReturn(con);
    when(con.prepareStatement(sql)).thenReturn(statement);
    when(statement.executeQuery()).thenThrow(new SQLException("boom"));
    uut =
        new PgSynchronizedQuery(
            "test", pipeline, connectionSupplier, sql, setter, () -> true, cursor, horizonProvider);

    assertThatThrownBy(() -> uut.run(false)).isInstanceOf(Exception.class);

    assertThat(cursor).hasValue(5);
  }

  @Test
  @SneakyThrows
  void skipsDatabaseWhenCursorAlreadyReachedHorizon() {
    AtomicLong cursor = new AtomicLong(42);
    when(horizonProvider.get()).thenReturn(new FactStreamHorizon(42));
    uut =
        new PgSynchronizedQuery(
            "test", pipeline, connectionSupplier, sql, setter, () -> true, cursor, horizonProvider);

    uut.run(false);

    verifyNoInteractions(connectionSupplier);
    verify(pipeline).process(argThat(Signal::indicatesFlush));
    assertThat(cursor).hasValue(42);
  }

  @Test
  void warnsWhenPipelineIsClosedDuringFinalFlush() {
    uut = queryWithHorizon(0);
    doThrow(new PipelineAlreadyClosedException())
        .when(pipeline)
        .process(any(Signal.FlushSignal.class));

    try (var logs = LogCaptor.forClass(PgSynchronizedQuery.class)) {
      uut.run(false);

      assertThat(logs.getLogEvents())
          .singleElement()
          .satisfies(
              event -> {
                assertThat(event.getLevel()).isEqualTo("WARN");
                assertThat(event.getFormattedMessage())
                    .isEqualTo("test skipping follow flush because the pipeline is already closed");
                assertThat(event.getThrowable()).isEmpty();
              });
    }
    verify(pipeline, never()).process(any(Signal.ErrorSignal.class));
    verify(serialToContinueFrom, never()).accumulateAndGet(anyLong(), any());
  }

  @Test
  void preservesQueryFailureWhenPipelineIsClosedDuringFinalFlush() {
    uut = queryWithHorizon(10);
    var queryFailure = new DataAccessResourceFailureException("connection unavailable");
    when(connectionSupplier.getPooledAsSingleDataSource(anyList())).thenThrow(queryFailure);
    doThrow(new PipelineAlreadyClosedException())
        .when(pipeline)
        .process(any(Signal.FlushSignal.class));

    assertThatThrownBy(() -> uut.run(false)).isSameAs(queryFailure);
    verify(pipeline, never()).process(any(Signal.ErrorSignal.class));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void logsOriginalFlushFailureBeforeNotifyingSubscriber(boolean pipelineClosed) {
    uut = queryWithHorizon(0);
    var flushFailure = new IllegalStateException("flush failed");
    var errorSignal = Signal.of(flushFailure);
    doThrow(flushFailure).when(pipeline).process(any(Signal.FlushSignal.class));

    try (var logs = LogCaptor.forClass(PgSynchronizedQuery.class)) {
      doAnswer(
              invocation -> {
                assertThat(logs.getLogEvents())
                    .singleElement()
                    .satisfies(
                        event -> {
                          assertThat(event.getLevel()).isEqualTo("ERROR");
                          assertThat(event.getThrowable().orElseThrow()).isSameAs(flushFailure);
                        });
                if (pipelineClosed) {
                  throw new PipelineAlreadyClosedException();
                }
                return null;
              })
          .when(pipeline)
          .process(errorSignal);

      uut.run(false);

      assertThat(logs.getLogEvents()).hasSize(1);
    }
    verify(pipeline).process(errorSignal);
    verify(serialToContinueFrom, never()).accumulateAndGet(anyLong(), any());
  }

  @Nested
  class FactRowCallbackHandlerTest {
    @Mock(lenient = true)
    private ResultSet rs;

    @Mock SubscriptionImpl subscription;

    @Mock Supplier<Boolean> isConnectedSupplier;

    @Mock AtomicLong serial;

    @Mock SubscriptionRequestTO request;
    @Mock PushbackServerPipeline pipe;

    @InjectMocks private PgSynchronizedQuery.FactRowCallbackHandler uut;

    @Test
    @SneakyThrows
    void test_notConnected() {
      when(isConnectedSupplier.get()).thenReturn(false);

      uut.processRow(rs);

      verifyNoInteractions(rs, serial, request);
    }

    @Test
    @SneakyThrows
    void test_rsClosed() {
      when(isConnectedSupplier.get()).thenReturn(true);
      when(rs.isClosed()).thenReturn(true);

      assertThatThrownBy(() -> uut.processRow(rs)).isInstanceOf(IllegalStateException.class);

      verifyNoInteractions(serial, request);
    }

    @Test
    @SneakyThrows
    void throwsIfResultSetClosed() {
      when(isConnectedSupplier.get()).thenReturn(true);
      when(rs.isClosed()).thenReturn(true);
      Assertions.assertThatThrownBy(() -> uut.processRow(rs))
          .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @SneakyThrows
    void notifiesErrorWhenNotCanceled() {
      when(isConnectedSupplier.get()).thenReturn(true);

      // it should appear open,
      when(rs.isClosed()).thenReturn(false);
      // until
      PSQLException mockException =
          mock(PSQLException.class, withSettings().strictness(Strictness.LENIENT));
      when(rs.getString(anyString())).thenThrow(mockException);

      uut.processRow(rs);
      verify(pipe).process(Signal.of(mockException));
    }

    @Test
    @SneakyThrows
    void notifiesErrorWhenCanceledButUnexpectedException() {
      when(isConnectedSupplier.get()).thenReturn(true);
      // it should appear open,
      when(rs.isClosed()).thenReturn(false);
      // until
      when(rs.getString(anyString())).thenThrow(RuntimeException.class);

      uut.processRow(rs);
      verify(pipe).process(any(Signal.ErrorSignal.class));
    }

    @Test
    @SneakyThrows
    void test_happyCase() {
      when(isConnectedSupplier.get()).thenReturn(true);

      when(rs.isClosed()).thenReturn(false);

      when(rs.getString(PgConstants.ALIAS_ID)).thenReturn("550e8400-e29b-11d4-a716-446655440000");
      when(rs.getString(PgConstants.ALIAS_NS)).thenReturn("foo");
      when(rs.getString(PgConstants.COLUMN_HEADER)).thenReturn("{}");
      when(rs.getString(PgConstants.COLUMN_PAYLOAD)).thenReturn("{}");
      when(rs.getLong(PgConstants.COLUMN_SER)).thenReturn(10L);

      uut.processRow(rs);

      verify(pipe, times(1)).process(any(Signal.FactSignal.class));
      verify(serial).set(10L);
    }

    @Test
    @SneakyThrows
    void test_exception_during_iteration() {
      when(isConnectedSupplier.get()).thenReturn(true);

      when(rs.isClosed()).thenReturn(false);

      when(rs.getString(PgConstants.ALIAS_ID)).thenReturn("550e8400-e29b-11d4-a716-446655440000");
      when(rs.getString(PgConstants.ALIAS_NS)).thenReturn("foo");
      when(rs.getString(PgConstants.COLUMN_HEADER)).thenReturn("{}");
      when(rs.getString(PgConstants.COLUMN_PAYLOAD)).thenReturn("{}");
      when(rs.getLong(PgConstants.COLUMN_SER)).thenReturn(10L);

      var exception = new IllegalArgumentException();
      doThrow(exception).when(pipe).process(any(Signal.FactSignal.class));

      uut.processRow(rs);

      verify(pipe).process(any(Signal.FactSignal.class));
      verify(pipe).process(Signal.of(exception));
      verify(rs).close();
      verify(serial, never()).set(10L);
    }
  }

  @Nested
  class Issue4127 {

    @Test
    @SneakyThrows
    void exception_during_flush_must_not_forward_fsp() {
      PgFact factToBeTransformed = mock(PgFact.class);
      SingleConnectionDataSource ds = mock(SingleConnectionDataSource.class);
      Connection con = Mockito.mock(Connection.class);
      PreparedStatement p = mock(PreparedStatement.class);

      when(connectionSupplier.getPooledAsSingleDataSource(anyList())).thenReturn(ds);
      when(ds.getConnection()).thenReturn(con);
      when(con.prepareStatement(anyString())).thenReturn(p);
      ResultSet rs = Mockito.mock(ResultSet.class);
      when(rs.next()).thenReturn(true, false); // one result
      when(p.executeQuery()).thenReturn(rs);

      try (MockedStatic<PgFact> mockStatic = Mockito.mockStatic(PgFact.class)) {
        mockStatic.when(() -> PgFact.from(rs)).thenReturn(factToBeTransformed);

        uut = queryWithHorizon(10);

        // lets assume a random exception during flush
        doNothing().when(pipeline).process(any(Signal.FactSignal.class));
        // the serial of the fact read
        when(rs.getLong(PgConstants.COLUMN_SER)).thenReturn(6L);
        doThrow(RuntimeException.class).when(pipeline).process(any(Signal.FlushSignal.class));

        // act
        uut.run(false);

        // Signal the flush failure so the client can resume from the last FSP it received.
        verify(pipeline).process(any(Signal.ErrorSignal.class));
      }
    }
  }
}
