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

import com.google.common.annotations.VisibleForTesting;
import java.sql.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.rowset.*;
import lombok.NonNull;
import lombok.experimental.Delegate;
import lombok.extern.slf4j.Slf4j;

/**
 * Executes a query and fetches the next page of rows into memory on a separate thread, while the
 * current page is being processed.
 *
 * <p>Lifecycle guarantee: when {@link #executeAndProcess} returns (normally or exceptionally), the
 * producer task has terminated, or at least has been told to stop and will do so without blocking.
 * The producer never blocks indefinitely on the hand-over queue, so it cannot outlive the consumer.
 */
@SuppressWarnings("java:S2142")
@Slf4j
public class PreFetchingQuery implements FetchingQuery {

  /** how often a waiting producer/consumer re-checks whether the other side is gone */
  private static final long POLL_INTERVAL_MILLIS = 100;

  /**
   * how long the consumer waits for the producer to finish its current page before closing the
   * ResultSet anyway
   */
  private static final long PRODUCER_TERMINATION_TIMEOUT_MILLIS = 30_000;

  private static final AtomicInteger THREAD_COUNTER = new AtomicInteger();

  private static final ExecutorService DEFAULT_EXECUTOR =
      Executors.newCachedThreadPool(
          r -> {
            Thread t = new Thread(r, "factcast-prefetch-" + THREAD_COUNTER.incrementAndGet());
            t.setDaemon(true);
            return t;
          });

  private final ExecutorService executor;

  public PreFetchingQuery() {
    this(DEFAULT_EXECUTOR);
  }

  @VisibleForTesting
  PreFetchingQuery(@NonNull ExecutorService executor) {
    this.executor = executor;
  }

  @Override
  public int executeAndProcess(
      @NonNull PreparedStatement ps,
      @NonNull RowProcessor rowProcessor,
      @NonNull CallbackAfterQueryFinished onFinished)
      throws SQLException {

    @SuppressWarnings("ReassignedVariable")
    int rows = 0;

    if (ps.getConnection().getAutoCommit())
      throw new IllegalArgumentException(
          "For PreFetchingQuery to work, we need to be in a transaction.");

    int fetchSize = ps.getFetchSize();
    if (fetchSize == 0)
      throw new IllegalArgumentException("Fetch size is not set on the PreparedStatement.");

    ArrayBlockingQueue<ResultSet> q =
        new ArrayBlockingQueue<>(1); // one in progress, one prefetched
    // set to half the fetch size, so that we end up using the
    // same kind of heap memory, if we have one RS in processing
    // and one waiting.
    ps.setFetchSize(Math.max(1, fetchSize / 2));

    // set by the consumer when it no longer takes pages from the queue
    AtomicBoolean consumerDone = new AtomicBoolean(false);
    // counted down by the producer when it has stopped touching the ResultSet
    CountDownLatch producerDone = new CountDownLatch(1);
    boolean producerStarted = false;

    try (ps;
        ResultSet resultSet = ps.executeQuery()) {
      try {
        onFinished.afterQueryFinished();

        executor.execute(() -> produce(resultSet, q, consumerDone, producerDone));
        producerStarted = true;

        // sync consumer
        try {
          int pageNumber = 0;
          boolean exhausted;
          do {
            exhausted = true;
            ResultSet page = take(q, producerDone);

            log.trace("processing page {}", ++pageNumber);

            while (page.next() && !ps.isClosed()) {
              exhausted = false;
              rowProcessor.process(page);
              rows++;
            }
          } while (!exhausted);

        } catch (InterruptedException e) {
          // in that case we do not care.
        }
        return rows;
      } finally {
        // tell the producer to stop and drop any pending hand-over, so that it cannot block.
        consumerDone.set(true);
        q.clear();
        // pgjdbc's ResultSet is not thread-safe, so we wait for the producer to let go of it,
        // before try-with-resources closes it.
        if (producerStarted) awaitProducerTermination(producerDone);
      }
    }
  }

  private static ResultSet take(
      @NonNull ArrayBlockingQueue<ResultSet> q, @NonNull CountDownLatch producerDone)
      throws InterruptedException {
    while (true) {
      ResultSet page = q.poll(POLL_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
      if (page != null) return page;
      // the producer always hands over a final page (empty or throwing) before it terminates,
      // unless it died unexpectedly. Make sure we do not wait forever in that case.
      if (producerDone.getCount() == 0) {
        page = q.poll();
        if (page != null) return page;
        return new ThrowingResultSet(
            new IllegalStateException("Prefetching producer terminated unexpectedly"));
      }
    }
  }

  private static void awaitProducerTermination(@NonNull CountDownLatch producerDone) {
    try {
      if (!producerDone.await(PRODUCER_TERMINATION_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))
        log.warn(
            "Prefetching producer did not terminate within {}ms, closing ResultSet anyway.",
            PRODUCER_TERMINATION_TIMEOUT_MILLIS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @SuppressWarnings({"java:S2095", "java:S1181"})
  private void produce(
      @NonNull ResultSet resultSet,
      @NonNull ArrayBlockingQueue<ResultSet> q,
      @NonNull AtomicBoolean consumerDone,
      @NonNull CountDownLatch producerDone) {
    try {
      int page = 0;
      // the ResultSet does NOT get closed when it is exhausted, so we need to detect the end
      // by getting an empty page.
      while (!consumerDone.get()) {
        CachedRowSet crs = RowSetProvider.newFactory().createCachedRowSet();
        log.trace("fetching page {} to memory (size={})", ++page, resultSet.getFetchSize());
        crs.populate(new ResultSetPage(resultSet));
        boolean lastPage = crs.size() == 0;
        if (!handOver(q, crs, consumerDone) || lastPage) {
          // either the consumer is gone, or it got the (empty) page that signals the end.
          return;
        }
      }
    } catch (Throwable e) {
      // we're relying on the consumer to instanceOf
      handOver(
          q,
          new ThrowingResultSet(e instanceof Exception ex ? ex : new SQLException(e)),
          consumerDone);
    } finally {
      producerDone.countDown();
    }
  }

  /**
   * Blocks until the given ResultSet was accepted by the queue, or the consumer is gone.
   *
   * @return true if the ResultSet was handed over, false if the consumer is gone
   */
  private static boolean handOver(
      @NonNull ArrayBlockingQueue<ResultSet> q,
      @NonNull ResultSet rs,
      @NonNull AtomicBoolean consumerDone) {
    try {
      while (!consumerDone.get()) {
        if (q.offer(rs, POLL_INTERVAL_MILLIS, TimeUnit.MILLISECONDS)) return true;
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    return false;
  }

  /**
   * Wraps a given ResultSet and limits the number of rows returned. Only intended for use with
   * CachedRowSet.
   */
  private static class ResultSetPage implements ResultSet {
    @Delegate final ResultSet rs;
    private final int limit;
    private int row = 0;

    public ResultSetPage(@NonNull ResultSet source) throws SQLException {
      rs = source;
      limit = source.getFetchSize();
    }

    public boolean next() throws SQLException {
      if (++row > limit) return false;
      else return rs.next();
    }
  }
}
