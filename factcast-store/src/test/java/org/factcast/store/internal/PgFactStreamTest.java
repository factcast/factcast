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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Level;
import com.google.common.eventbus.EventBus;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import javax.sql.DataSource;
import lombok.SneakyThrows;
import org.assertj.core.api.Assertions;
import org.factcast.core.*;
import org.factcast.core.spec.FactSpec;
import org.factcast.core.subscription.FactStreamHorizon;
import org.factcast.core.subscription.SubscriptionRequestTO;
import org.factcast.store.*;
import org.factcast.store.internal.catchup.*;
import org.factcast.store.internal.horizon.FactStreamHorizonProvider;
import org.factcast.store.internal.listen.*;
import org.factcast.store.internal.logsuppression.*;
import org.factcast.store.internal.pipeline.PushbackServerPipeline;
import org.factcast.store.internal.pipeline.Signal;
import org.factcast.store.internal.query.PgFactIdToSerialMapper;
import org.factcast.store.internal.telemetry.PgStoreTelemetry;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.postgresql.util.*;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings({"unused"})
class PgFactStreamTest {

  @Mock PgConnectionSupplier connectionSupplier;
  @Mock EventBus eventBus;
  @Mock PgFactIdToSerialMapper id2ser;
  @Mock PgCatchupFactory pgCatchupFactory;
  @Mock FactStreamHorizonProvider horizonProvider;
  @Mock PushbackServerPipeline pipeline;
  @Mock PgStoreTelemetry telemetry;
  @Mock StoreConfigurationProperties props;
  @Mock SubscriptionRequestTO reqTo;
  @Spy LogSuppression logSuppression = new DefaultLogSuppression(Level.INFO, 0, 0);
  @Mock CatchupDataSource mds;

  @InjectMocks @Spy PgFactStream uut;

  @BeforeEach
  void isolateFastForwardLookup() {
    lenient().doNothing().when(uut).fastForward(any(), any());
  }

  private static FactStreamHorizon horizon(long factSerial) {
    return new FactStreamHorizon(factSerial);
  }

  @Nested
  class WhenConnecting {
    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    Connection c;

    @Mock private Statement s;

    @Mock SingleConnectionDataSource ds;
    @Mock PgSynchronizedQuery pgSynchronizedQuery;
    final FactStreamHorizon initialHorizon = FactStreamHorizon.empty();

    @BeforeEach
    void setup() {
      // doReturn(ds).when(uut).createSingleDataSource(reqTo);
      lenient().doReturn(pgSynchronizedQuery).when(uut).createPgSynchronizedQuery();
      // doNothing().when(uut).catchupAndFastForward(any(), any(), any());
      lenient().doNothing().when(uut).follow(any(), any());
      lenient().when(horizonProvider.get()).thenReturn(initialHorizon);
      lenient().when(connectionSupplier.dataSource()).thenReturn(ds);
      lenient().when(reqTo.debugInfo()).thenReturn("foo");
      lenient().when(uut.catchupConnectionModifiers(reqTo)).thenReturn(Collections.emptyList());
      lenient().doReturn(mds).when(uut).createCatchupDataSource(ds, pipeline);
      lenient().when(reqTo.debugInfo()).thenReturn("test-debug-info");
    }

    @AfterEach
    void tearDown() {
      logSuppression.stop();
    }

    @SneakyThrows
    @Test
    void catchesUpAndFollows() {
      doNothing().when(uut).doCatchup();

      uut.connect();

      verify(telemetry).onConnect(reqTo);
      verify(uut).initializeSerialToStartAfter();
      verify(uut).doCatchup();
      verify(uut).follow(reqTo, pgSynchronizedQuery);
    }

    @SneakyThrows
    @Test
    void sendsStreamInfoSignal() {

      when(pgCatchupFactory.create(any(), any(), any(), any(FactStreamHorizon.class), any(), any()))
          .thenReturn(
              new PgCatchup() {
                @Override
                public void fastForward(long serialToStartFrom) {}

                public void run() {}
              });
      lenient().when(uut.catchupPhaseOne(ds, initialHorizon)).thenReturn(12L);

      when(reqTo.streamInfo()).thenReturn(true);
      uut.doCatchup();
      verify(pipeline, times(1)).process(any(Signal.FactStreamInfoSignal.class));
    }
  }

  @Nested
  class WhenCreatingSingleDataSource {
    @Mock SingleConnectionDataSource ds;

    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    Connection c;

    @Mock private Statement s;

    @SneakyThrows
    @Test
    void setsModifiers() {
      when(reqTo.debugInfo()).thenReturn("foo");
      when(ds.getConnection()).thenReturn(c);
      when(c.createStatement()).thenReturn(s);
      when(uut.catchupConnectionModifiers(reqTo))
          .thenReturn(Collections.singletonList(ConnectionModifier.withCustomPlanForced()));

      CatchupDataSource catchupDataSource = uut.createCatchupDataSource(ds, pipeline);
      verify(c).createStatement();
      verify(s).execute("SET plan_cache_mode='force_custom_plan'");
    }
  }

  @Nested
  class WhenCatchingUpAndFastForwarding {
    @Mock SingleConnectionDataSource ds;
    final FactStreamHorizon initialHorizon = horizon(66L);

    @BeforeEach
    @SneakyThrows
    void setup() {
      lenient().doNothing().when(uut).doCatchup();
      lenient().when(reqTo.debugInfo()).thenReturn("foo");
      lenient().when(horizonProvider.get()).thenReturn(initialHorizon);
    }

    @SneakyThrows
    @Test
    void nonEphemeralRequestCatchesUp() {
      when(reqTo.ephemeral()).thenReturn(false);

      uut.connect();

      assertThat(uut.serial().get()).isZero();
      verify(uut).doCatchup();
    }

    @SneakyThrows
    @Test
    void onlyFastForwardsOnEphemeralRequest() {
      when(reqTo.ephemeral()).thenReturn(true);

      UUID targetId = UUID.randomUUID();
      try (var templates =
          mockConstruction(
              JdbcTemplate.class,
              (jdbc, context) ->
                  when(jdbc.queryForObject(anyString(), eq(UUID.class), eq(66L)))
                      .thenReturn(targetId))) {
        uut.connect();

        var order = inOrder(pipeline);
        order.verify(pipeline).process(Signal.of(FactStreamPosition.of(targetId, 66L)));
        order.verify(pipeline).process(any(Signal.CatchupSignal.class));
        assertThat(uut.serial()).hasValue(66L);
        verify(uut, never()).doCatchup();
      }
    }

    @Test
    void ephemeralRequestOnEmptyStore() throws Exception {
      when(reqTo.ephemeral()).thenReturn(true);
      when(horizonProvider.get()).thenReturn(FactStreamHorizon.empty());

      try (var templates = mockConstruction(JdbcTemplate.class)) {
        uut.connect();

        assertThat(templates.constructed()).isEmpty();
        assertThat(uut.serial()).hasValue(0L);
        verify(pipeline, never()).process(any(Signal.FastForwardSignal.class));
        verify(pipeline).process(any(Signal.CatchupSignal.class));
        verify(pipeline).process(any(Signal.CompleteSignal.class));
        verify(uut, never()).doCatchup();
      }
    }

    @SneakyThrows
    @Test
    void signalsCatchup() {
      doReturn(true).when(uut).isConnected();

      uut.connect();

      verify(telemetry).onCatchup(reqTo);
      verify(pipeline, times(1)).process(any(Signal.CatchupSignal.class));
    }
  }

  @Nested
  class WhenFollowing {
    @Mock PgSynchronizedQuery query;
    @Mock QueryExecutor queryExecutor;

    @Test
    void doesNothingIfNotConnected() {
      doReturn(false).when(uut).isConnected();

      uut.follow(reqTo, query);

      verifyNoInteractions(telemetry);
      verifyNoInteractions(eventBus);
      verifyNoInteractions(pipeline);
    }

    @Test
    void registersQueryExecutorIfRequestIsContinuous() {
      var maxBatchDelay = 0L;
      doReturn(true).when(uut).isConnected();
      doReturn(queryExecutor).when(uut).createQueryExecutor(reqTo, query);
      when(reqTo.continuous()).thenReturn(true);

      uut.follow(reqTo, query);

      verify(telemetry, times(1)).onFollow(reqTo);
      verify(eventBus, times(1)).register(queryExecutor);
      verify(queryExecutor, times(1)).trigger();
      verifyNoInteractions(pipeline);
    }

    @Test
    void computesDelayForConsumers() {
      var maxBatchDelay = 100L;
      doReturn(true).when(uut).isConnected();
      when(reqTo.continuous()).thenReturn(true);

      uut.follow(reqTo, query);

      verify(uut).createQueryExecutor(eq(reqTo), eq(query));
      verifyNoInteractions(pipeline);
    }

    @Test
    void signalsCompleteIfRequestIsNotContinuous() {
      doReturn(true).when(uut).isConnected();
      when(reqTo.continuous()).thenReturn(false);

      uut.follow(reqTo, query);

      verify(pipeline, times(1)).process(any(Signal.CompleteSignal.class));
      verify(telemetry, times(1)).onComplete(reqTo);
      verifyNoInteractions(eventBus);
    }

    @Test
    void createsFollowQueryWithoutUpperSerialBound() {
      when(reqTo.specs()).thenReturn(List.of(FactSpec.ns("*")));
      when(reqTo.debugInfo()).thenReturn("test");

      PgSynchronizedQuery query = uut.createPgSynchronizedQuery();

      assertThat(query).extracting("sql").asString().contains("ser>?").doesNotContain("ser<=?");
      assertThat(query).extracting("horizonProvider").isSameAs(horizonProvider);
    }
  }

  @Nested
  class FastForward {

    @Mock PrimaryDataSourceSupplier primary;
    @Mock SingleConnectionDataSource primaryDataSource;

    @BeforeEach
    void useRealFastForward() {
      doCallRealMethod().when(uut).fastForward(any(), any());
    }

    @Test
    void noFfwdNotConnected() {
      uut.close();
      uut.fastForward(horizon(1000), primary);

      verify(pipeline, never()).process(any(Signal.class));
      verifyNoInteractions(primary);
    }

    @Test
    void noFfwdIfNoTarget() {
      UUID uuid = UUID.randomUUID();

      uut.fastForward(FactStreamHorizon.empty(), primary);

      verifyNoInteractions(pipeline, primary);
    }

    @Test
    void ffwdIfTargetAhead() {
      UUID targetId = UUID.randomUUID();
      long targetSer = 1000;
      when(primary.get()).thenReturn(primaryDataSource);

      try (var templates =
          mockConstruction(
              JdbcTemplate.class,
              (jdbc, context) -> {
                assertThat(context.arguments()).hasSize(1);
                assertThat(context.arguments().get(0)).isSameAs(primaryDataSource);
                when(jdbc.queryForObject(
                        "SELECT (header->>'id')::uuid FROM fact WHERE ser=?",
                        UUID.class,
                        targetSer))
                    .thenReturn(targetId);
              })) {
        uut.fastForward(new FactStreamHorizon(targetSer), primary);

        verify(templates.constructed().get(0))
            .queryForObject(
                "SELECT (header->>'id')::uuid FROM fact WHERE ser=?", UUID.class, targetSer);
        verify(pipeline).process(Signal.of(FactStreamPosition.of(targetId, targetSer)));
        assertThat(uut.serial()).hasValue(targetSer);
      }
    }

    @Test
    void noFfwdIfTargetBehind() {
      uut.serial().set(10);

      uut.fastForward(horizon(9), primary);

      verifyNoInteractions(pipeline, primary);
    }

    @Test
    void noFfwdIfTargetBehindConsumed() {
      UUID uuid = UUID.randomUUID();
      uut.serial().set(6);

      uut.fastForward(horizon(5), primary);

      verifyNoInteractions(pipeline, primary);
    }
  }

  @Nested
  class FactRowCallbackHandlerTest {
    @Mock(strictness = Mock.Strictness.LENIENT)
    private ResultSet rs;

    @Mock Supplier<Boolean> isConnectedSupplier;

    @Mock AtomicLong serial;

    @Mock SubscriptionRequestTO request;
    @Mock PushbackServerPipeline factPipeline;

    @InjectMocks private PgSynchronizedQuery.FactRowCallbackHandler uut;

    @Test
    @SneakyThrows
    void test_notConnected() {
      when(isConnectedSupplier.get()).thenReturn(false);

      uut.processRow(rs);

      verifyNoInteractions(rs, factPipeline, serial, request);
    }

    @Test
    @SneakyThrows
    void notifiesErrorWhenNotCanceled() {
      when(isConnectedSupplier.get()).thenReturn(true);

      // it should appear open,
      when(rs.isClosed()).thenReturn(false);
      // until
      PSQLException mockException =
          mock(
              PSQLException.class,
              withSettings().strictness(org.mockito.quality.Strictness.LENIENT));
      when(rs.getString(anyString())).thenThrow(mockException);

      uut.processRow(rs);
      verify(factPipeline).process(Signal.of(mockException));
    }

    @Test
    @SneakyThrows
    void notifiesErrorWhenUnexpectedException() {
      when(isConnectedSupplier.get()).thenReturn(true);
      // it should appear open,
      when(rs.isClosed()).thenReturn(false);
      // until
      when(rs.getString(anyString())).thenThrow(RuntimeException.class);

      uut.processRow(rs);
      verify(factPipeline).process(any(Signal.ErrorSignal.class));
    }

    @Test
    @SneakyThrows
    void test_rsClosed() {
      when(isConnectedSupplier.get()).thenReturn(true);
      when(rs.isClosed()).thenReturn(true);

      org.assertj.core.api.Assertions.assertThatThrownBy(() -> uut.processRow(rs))
          .isInstanceOf(IllegalStateException.class);

      verifyNoInteractions(factPipeline, serial, request);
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

      verify(factPipeline, times(1)).process(any(Signal.FactSignal.class));
      verify(serial).set(10L);
    }

    @Test
    @SneakyThrows
    void test_exception() {
      when(isConnectedSupplier.get()).thenReturn(true);

      when(rs.isClosed()).thenReturn(false);

      when(rs.getString(PgConstants.ALIAS_ID)).thenReturn("550e8400-e29b-11d4-a716-446655440000");
      when(rs.getString(PgConstants.ALIAS_NS)).thenReturn("foo");
      when(rs.getString(PgConstants.COLUMN_HEADER)).thenReturn("{}");
      when(rs.getString(PgConstants.COLUMN_PAYLOAD)).thenReturn("{}");
      when(rs.getLong(PgConstants.COLUMN_SER)).thenReturn(10L);

      var exception = new IllegalArgumentException();
      doThrow(exception).when(factPipeline).process(any(Signal.FactSignal.class));

      uut.processRow(rs);

      verify(factPipeline, times(1)).process(any(Signal.FactSignal.class));
      verify(factPipeline).process(Signal.of(exception));
      verify(rs).close();
      verify(serial, never()).set(10L);
    }
  }

  @Nested
  class WhenCatchingUp {
    @Mock SingleConnectionDataSource ds;
    @Mock DataSource p1Ds;
    @Mock Connection p1Connection;
    final FactStreamHorizon initialHorizon = horizon(24);

    @BeforeEach
    void setup() {
      lenient().when(reqTo.debugInfo()).thenReturn("test-debug-info");
      lenient().when(horizonProvider.get()).thenReturn(initialHorizon);
      lenient().doReturn(ds).when(connectionSupplier).dataSource();
      lenient().doReturn(mds).when(uut).createCatchupDataSource(ds, pipeline);
      lenient().when(uut.isConnected()).thenReturn(true);
    }

    @SneakyThrows
    @Test
    void ifDisconnected_doNothing() {
      when(uut.isConnected()).thenReturn(false);

      uut.doCatchup();

      verifyNoInteractions(pgCatchupFactory);
    }

    @SneakyThrows
    @Test
    void ifConnected_catchupTwice() {
      when(uut.isConnected()).thenReturn(true);
      doReturn(12L).when(uut).catchupPhaseOne(any(), same(initialHorizon));
      doNothing().when(uut).catchupPhaseTwo(any(), eq(12L), same(initialHorizon));
      doReturn(mds).when(uut).createCatchupDataSource(any(), any());
      uut.doCatchup();

      verify(uut).catchupPhaseOne(any(), same(initialHorizon));
      verify(uut).catchupPhaseTwo(any(), eq(12L), same(initialHorizon));
    }

    @SneakyThrows
    @Test
    void usesPrimaryDataSourceForBothPhasesByDefault() {
      PgCatchup catchup1 = mock(PgCatchup.class);
      PgCatchup catchup2 = mock(PgCatchup.class);
      when(uut.isConnected()).thenReturn(true);
      when(pgCatchupFactory.create(any(), any(), any(), any(FactStreamHorizon.class), any(), any()))
          .thenReturn(catchup1, catchup2);
      uut.doCatchup();

      AtomicLong serial = uut.serial();
      verify(pgCatchupFactory)
          .create(
              same(reqTo),
              same(pipeline),
              same(serial),
              same(initialHorizon),
              same(mds),
              eq(PgCatchupFactory.Phase.PHASE_1));
      verify(pgCatchupFactory)
          .create(
              same(reqTo),
              same(pipeline),
              same(serial),
              same(initialHorizon),
              same(mds),
              eq(PgCatchupFactory.Phase.PHASE_2));

      // or equivalent:
      verify(uut).catchupPhaseOne(mds, initialHorizon);
      verify(uut)
          .catchupPhaseTwo(
              ArgumentMatchers.argThat(p -> p.get() == mds), eq(24L), same(initialHorizon));

      verify(catchup2).fastForward(24L);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void interruptedPhaseOneDoesNotFastForwardOrFollow(boolean offloaded) throws Exception {
      OffloadDataSource offload = offloaded ? mock(OffloadDataSource.class) : null;
      PgFactStream stream =
          spy(
              new PgFactStream(
                  connectionSupplier,
                  offload,
                  eventBus,
                  id2ser,
                  pgCatchupFactory,
                  horizonProvider,
                  pipeline,
                  telemetry,
                  props,
                  reqTo,
                  logSuppression));
      doReturn(mds).when(stream).createCatchupDataSource(any(DataSource.class), same(pipeline));
      if (offloaded) when(horizonProvider.readFrom(mds)).thenReturn(initialHorizon);
      PgCatchup catchup = mock(PgCatchup.class);
      when(pgCatchupFactory.create(
              any(),
              any(),
              any(),
              any(FactStreamHorizon.class),
              any(),
              eq(PgCatchupFactory.Phase.PHASE_1)))
          .thenReturn(catchup);
      lenient()
          .when(
              pgCatchupFactory.create(
                  any(),
                  any(),
                  any(),
                  any(FactStreamHorizon.class),
                  any(),
                  eq(PgCatchupFactory.Phase.PHASE_2)))
          .thenReturn(mock(PgCatchup.class));
      InterruptedException interruption = new InterruptedException("Consumer interrupted");
      doAnswer(
              invocation -> {
                stream.serial().set(11);
                Thread.currentThread().interrupt();
                throw new SQLException("Interrupted while fetching catchup page", interruption);
              })
          .when(catchup)
          .run();

      try {
        RuntimeException failure = assertThrows(RuntimeException.class, stream::connect);
        assertThat(failure).hasRootCause(interruption);
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        assertThat(stream.serial().get()).isEqualTo(11);
        verify(stream, never()).catchupPhaseTwo(any(), anyLong(), any(FactStreamHorizon.class));
        verify(stream, never()).fastForward(any(), any());
        verify(stream, never()).follow(any(), any());
        verify(telemetry, never()).onCatchup(any());
        verify(pipeline, never()).process(any(Signal.CatchupSignal.class));
        verify(mds).close();
        if (offloaded) verify(stream, never()).createCatchupDataSource(ds, pipeline);
      } finally {
        // Clear only the test's interrupt so subsequent tests can use the same JUnit thread.
        Thread.interrupted();
      }
    }

    @SneakyThrows
    @Test
    void phase2UsesPrimaryDataSourceAndStartsFromPhase1Horizon() {
      long phase1Hwm = 123L;

      PgCatchup catchup2 = mock(PgCatchup.class);
      when(pgCatchupFactory.create(
              any(),
              any(),
              any(),
              any(FactStreamHorizon.class),
              any(),
              eq(PgCatchupFactory.Phase.PHASE_2)))
          .thenReturn(catchup2);

      doReturn(phase1Hwm).when(uut).catchupPhaseOne(any(), any(FactStreamHorizon.class));

      uut.doCatchup();

      verify(uut)
          .catchupPhaseTwo(
              ArgumentMatchers.argThat(supplier -> supplier.get() == mds),
              eq(phase1Hwm),
              same(initialHorizon));
    }

    @SneakyThrows
    @Test
    void phaseTwoForwardsToPhase1HwmThenRunsThenFfwdToInitialHwm() {
      long phase1Hwm = 100L;
      FactStreamHorizon initialHorizon = horizon(200L);
      PgCatchup pgCatchup2 = mock(PgCatchup.class);

      when(uut.isConnected()).thenReturn(true);
      DataSource ds = mock(DataSource.class);
      try {
        when(ds.getConnection()).thenReturn(mock(Connection.class));
      } catch (SQLException e) {
        throw new RuntimeException(e);
      }
      when(connectionSupplier.dataSource()).thenReturn(ds);
      doReturn(Collections.emptyList()).when(uut).catchupConnectionModifiers(any());
      when(horizonProvider.get()).thenReturn(initialHorizon);
      when(pgCatchupFactory.create(
              any(),
              any(),
              any(),
              any(FactStreamHorizon.class),
              any(),
              eq(PgCatchupFactory.Phase.PHASE_2)))
          .thenReturn(pgCatchup2);
      doReturn(phase1Hwm).when(uut).catchupPhaseOne(any(), same(initialHorizon));

      uut.doCatchup();

      InOrder inOrder = inOrder(pgCatchup2, uut);
      inOrder.verify(pgCatchup2).fastForward(phase1Hwm);
      inOrder.verify(pgCatchup2).run();
      inOrder.verify(uut).fastForward(same(initialHorizon), any());
    }

    @Nested
    class WhenCheckingOffload {
      @Mock OffloadDataSource offloadDataSource;
      @Mock PgConnectionSupplier connectionSupplier;
      @Mock EventBus eventBus;
      @Mock PgFactIdToSerialMapper idToSerMapper;
      @Mock PgCatchupFactory pgCatchupFactory;
      @Mock FactStreamHorizonProvider horizonProvider;
      @Mock PushbackServerPipeline pipeline;
      @Mock PgStoreTelemetry telemetry;
      @Mock StoreConfigurationProperties props;
      @Mock SubscriptionRequestTO reqTo;
      @Mock SingleConnectionDataSource ds;
      @Mock CatchupDataSource mds;

      @BeforeEach
      void setup() {
        lenient().when(connectionSupplier.dataSource()).thenReturn(ds);
      }

      @SneakyThrows
      @Test
      void phase1UsesPrimaryIfOffloadIsNull() {
        FactStreamHorizon primaryHorizon = horizon(123);
        PgFactStream uut =
            spy(
                new PgFactStream(
                    connectionSupplier,
                    null,
                    eventBus,
                    idToSerMapper,
                    pgCatchupFactory,
                    horizonProvider,
                    pipeline,
                    telemetry,
                    props,
                    reqTo,
                    logSuppression));
        doNothing().when(uut).fastForward(any(), any());
        lenient().doReturn(true).when(uut).isConnected();
        lenient().doReturn(mds).when(uut).createCatchupDataSource(any(DataSource.class), any());
        lenient().when(horizonProvider.get()).thenReturn(primaryHorizon);
        lenient().doReturn(123L).when(uut).catchupPhaseOne(any(), same(primaryHorizon));
        lenient()
            .doNothing()
            .when(uut)
            .catchupPhaseTwo(any(), anyLong(), any(FactStreamHorizon.class));

        uut.doCatchup();

        verify(uut).catchupPhaseOne(mds, primaryHorizon);
      }

      @SneakyThrows
      @Test
      void phase1UsesOffloadIfProvided() {
        FactStreamHorizon primaryHorizon = horizon(123);
        FactStreamHorizon offloadHorizon = horizon(100);
        PgFactStream uut =
            spy(
                new PgFactStream(
                    connectionSupplier,
                    offloadDataSource,
                    eventBus,
                    idToSerMapper,
                    pgCatchupFactory,
                    horizonProvider,
                    pipeline,
                    telemetry,
                    props,
                    reqTo,
                    logSuppression));
        doNothing().when(uut).fastForward(any(), any());
        lenient().doReturn(true).when(uut).isConnected();
        lenient().doReturn(mds).when(uut).createCatchupDataSource(any(DataSource.class), any());
        lenient().when(horizonProvider.get()).thenReturn(primaryHorizon);
        lenient().when(horizonProvider.readFrom(mds)).thenReturn(offloadHorizon);
        lenient().doReturn(100L).when(uut).catchupPhaseOne(any(), same(offloadHorizon));
        lenient()
            .doNothing()
            .when(uut)
            .catchupPhaseTwo(any(), anyLong(), any(FactStreamHorizon.class));

        uut.doCatchup();

        verify(uut).catchupPhaseOne(mds, offloadHorizon);
        verify(uut).catchupPhaseTwo(any(), eq(100L), same(primaryHorizon));
        // Verify that createCatchupDataSource was called with offloadDataSource
        verify(uut).createCatchupDataSource(offloadDataSource, pipeline);
      }

      @Test
      void sqlFailureOnOffloadFallsBackFromLastProcessedSerial() throws Exception {
        PgFactStream stream =
            spy(
                new PgFactStream(
                    connectionSupplier,
                    offloadDataSource,
                    eventBus,
                    idToSerMapper,
                    pgCatchupFactory,
                    horizonProvider,
                    pipeline,
                    telemetry,
                    props,
                    reqTo,
                    logSuppression));
        doNothing().when(stream).fastForward(any(), any());
        doReturn(mds).when(stream).createCatchupDataSource(any(DataSource.class), same(pipeline));
        when(horizonProvider.get()).thenReturn(initialHorizon);
        when(horizonProvider.readFrom(mds)).thenReturn(initialHorizon);
        PgCatchup catchup1 = mock(PgCatchup.class);
        PgCatchup catchup2 = mock(PgCatchup.class);
        when(pgCatchupFactory.create(
                any(),
                any(),
                any(),
                any(FactStreamHorizon.class),
                any(),
                eq(PgCatchupFactory.Phase.PHASE_1)))
            .thenReturn(catchup1);
        when(pgCatchupFactory.create(
                any(),
                any(),
                any(),
                any(FactStreamHorizon.class),
                any(),
                eq(PgCatchupFactory.Phase.PHASE_2)))
            .thenReturn(catchup2);
        doAnswer(
                invocation -> {
                  stream.serial().set(11);
                  throw new SQLException("Offload unavailable");
                })
            .when(catchup1)
            .run();

        stream.doCatchup();

        verify(stream).createCatchupDataSource(offloadDataSource, pipeline);
        verify(stream).createCatchupDataSource(ds, pipeline);
        InOrder order = inOrder(catchup2, stream);
        order.verify(catchup2).fastForward(11);
        order.verify(catchup2).run();
        order.verify(stream).fastForward(same(initialHorizon), any());
      }

      @SneakyThrows
      @Test
      void capsOffloadHorizonAtPrimaryHorizon() {
        FactStreamHorizon primaryHorizon = horizon(123);
        PgFactStream uut =
            spy(
                new PgFactStream(
                    connectionSupplier,
                    offloadDataSource,
                    eventBus,
                    idToSerMapper,
                    pgCatchupFactory,
                    horizonProvider,
                    pipeline,
                    telemetry,
                    props,
                    reqTo,
                    logSuppression));
        doNothing().when(uut).fastForward(any(), any());
        lenient().doReturn(true).when(uut).isConnected();
        lenient().doReturn(mds).when(uut).createCatchupDataSource(any(DataSource.class), any());
        when(horizonProvider.get()).thenReturn(primaryHorizon);
        when(horizonProvider.readFrom(mds)).thenReturn(horizon(200));
        doReturn(123L).when(uut).catchupPhaseOne(same(mds), same(primaryHorizon));
        doNothing().when(uut).catchupPhaseTwo(any(), anyLong(), any(FactStreamHorizon.class));

        uut.doCatchup();

        verify(uut).catchupPhaseOne(mds, primaryHorizon);
      }

      @SneakyThrows
      @Test
      void offloadHorizonReadFailureLeavesWholeRangeForPrimaryPhaseTwo() {
        FactStreamHorizon primaryHorizon = horizon(123);
        PgFactStream uut =
            spy(
                new PgFactStream(
                    connectionSupplier,
                    offloadDataSource,
                    eventBus,
                    idToSerMapper,
                    pgCatchupFactory,
                    horizonProvider,
                    pipeline,
                    telemetry,
                    props,
                    reqTo,
                    logSuppression));
        uut.serial().set(5);
        doNothing().when(uut).fastForward(any(), any());
        lenient().doReturn(true).when(uut).isConnected();
        lenient().doReturn(mds).when(uut).createCatchupDataSource(any(DataSource.class), any());
        when(horizonProvider.get()).thenReturn(primaryHorizon);
        when(horizonProvider.readFrom(mds))
            .thenThrow(new DataAccessResourceFailureException("offload unavailable"));
        doNothing().when(uut).catchupPhaseTwo(any(), anyLong(), any(FactStreamHorizon.class));

        uut.doCatchup();

        verify(uut).catchupPhaseTwo(any(), eq(5L), same(primaryHorizon));
      }
    }

    @SneakyThrows
    @Test
    void setsMdcDuringFromScratchCatchup() {
      doReturn(ds).when(connectionSupplier).dataSource();
      doReturn(mds).when(uut).createCatchupDataSource(ds, pipeline);

      // serial is 0 by default → from scratch

      PgCatchup catchup = mock(PgCatchup.class);
      when(pgCatchupFactory.create(any(), any(), any(), any(FactStreamHorizon.class), any(), any()))
          .thenReturn(catchup);
      when(uut.isConnected()).thenReturn(true);
      doNothing().when(uut).catchupPhaseTwo(any(), anyLong(), any(FactStreamHorizon.class));

      doAnswer(
              invocation -> {
                assertThat(MDC.get(DefaultLogSuppression.MDC_KEY)).isNotNull();
                return null;
              })
          .when(catchup)
          .run();

      uut.doCatchup();

      assertThat(MDC.get(DefaultLogSuppression.MDC_KEY)).isNull();
    }

    @SneakyThrows
    @Test
    void doesNotSetMdcWhenNotFromScratch() {
      doReturn(ds).when(connectionSupplier).dataSource();
      doReturn(mds).when(uut).createCatchupDataSource(ds, pipeline);

      lenient().when(reqTo.startingAfter()).thenReturn(Optional.of(UUID.randomUUID()));
      uut.serial().set(42L);
      PgCatchup catchup = mock(PgCatchup.class);
      when(uut.isConnected()).thenReturn(true);
      when(pgCatchupFactory.create(any(), any(), any(), any(FactStreamHorizon.class), any(), any()))
          .thenReturn(catchup, catchup);

      doAnswer(
              invocation -> {
                assertThat(MDC.get(DefaultLogSuppression.MDC_KEY)).isNull();
                return null;
              })
          .when(catchup)
          .run();

      uut.doCatchup();
    }

    @SneakyThrows
    @Test
    void doesNotSetMdcWhenNopSuppressionUsed() {
      doReturn(ds).when(connectionSupplier).dataSource();

      uut =
          spy(
              new PgFactStream(
                  connectionSupplier,
                  eventBus,
                  id2ser,
                  pgCatchupFactory,
                  horizonProvider,
                  pipeline,
                  telemetry,
                  props,
                  reqTo,
                  new NopLogSuppression()));
      doNothing().when(uut).fastForward(any(), any());

      doReturn(mds).when(uut).createCatchupDataSource(ds, pipeline);
      // serial is 0 → from scratch, but property is null → no MDC marking

      PgCatchup catchup = mock(PgCatchup.class);
      when(uut.isConnected()).thenReturn(true);
      when(pgCatchupFactory.create(any(), any(), any(), any(FactStreamHorizon.class), any(), any()))
          .thenReturn(catchup, catchup);

      doAnswer(
              invocation -> {
                assertThat(MDC.get(DefaultLogSuppression.MDC_KEY)).isNull();
                return null;
              })
          .when(catchup)
          .run();

      uut.doCatchup();
    }

    @SneakyThrows
    @Test
    void clearsMdcEvenOnException() {
      PgCatchup catchup = mock(PgCatchup.class);
      when(uut.isConnected()).thenReturn(true);
      when(pgCatchupFactory.create(any(), any(), any(), any(FactStreamHorizon.class), any(), any()))
          .thenReturn(catchup);

      doAnswer(
              i -> {
                assertThat(MDC.get(DefaultLogSuppression.MDC_KEY)).isNotNull();
                throw new RuntimeException("boom");
              })
          .when(catchup)
          .run();

      Assertions.assertThatThrownBy(
              () -> {
                uut.doCatchup();
              })
          .isInstanceOf(CatchupException.class);

      assertThat(MDC.get(DefaultLogSuppression.MDC_KEY)).isNull();
    }
  }

  @Nested
  class WhenInitializingSerialToStartAfter {

    @Test
    void fromScratch() {
      when(reqTo.startingAfter()).thenReturn(Optional.empty());
      uut.initializeSerialToStartAfter();
      assertThat(uut.serial()).hasValue(0);
    }

    @Test
    void fromId() {
      UUID id = UUID.randomUUID();
      when(reqTo.startingAfter()).thenReturn(Optional.of(id));
      when(id2ser.retrieve(id)).thenReturn(123L);
      uut.initializeSerialToStartAfter();
      assertThat(uut.serial()).hasValue(123L);
    }

    @Test
    void fromUnknownId() {
      UUID id = UUID.randomUUID();
      when(reqTo.startingAfter()).thenReturn(Optional.of(id));
      when(id2ser.retrieve(id)).thenReturn(0L);
      uut.initializeSerialToStartAfter();
      assertThat(uut.serial()).hasValue(0);
    }
  }
}
