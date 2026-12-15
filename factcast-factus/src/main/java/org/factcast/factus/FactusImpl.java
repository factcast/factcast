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
package org.factcast.factus;

import static org.factcast.factus.metrics.TagKeys.CLASS;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Preconditions;
import com.google.common.collect.Iterables;
import com.google.common.util.concurrent.Uninterruptibles;
import io.micrometer.core.instrument.*;
import jakarta.annotation.Nullable;
import java.time.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.factcast.core.*;
import org.factcast.core.spec.FactSpec;
import org.factcast.core.subscription.*;
import org.factcast.core.subscription.observer.FactObserver;
import org.factcast.factus.batch.*;
import org.factcast.factus.event.*;
import org.factcast.factus.event.EventObject;
import org.factcast.factus.lock.*;
import org.factcast.factus.lock.Locked;
import org.factcast.factus.metrics.*;
import org.factcast.factus.projection.*;
import org.factcast.factus.projector.*;
import org.factcast.factus.snapshot.*;

/** Single entry point to the factus API. */
@RequiredArgsConstructor
@Slf4j
public class FactusImpl implements Factus {

  // maybe configurable some day ?
  public static final int PROGRESS_INTERVAL = 10000;

  private final FactCast fc;

  private final ProjectorFactory ehFactory;

  private final EventConverter eventConverter;

  private final AggregateRepository aggregateSnapshotRepository;

  private final SnapshotRepository projectionSnapshotRepository;

  private final FactusMetrics factusMetrics;

  private final AtomicBoolean closed = new AtomicBoolean();

  private final Set<SubscriptionWriter> writers = new LinkedHashSet<>();
  private final ThreadLocal<Boolean> inWriterCallback = new ThreadLocal<>();

  @Override
  public @NonNull PublishBatch batch() {
    return new DefaultPublishBatch(fc, eventConverter);
  }

  @Override
  public <T> T publish(@NonNull EventObject e, @NonNull Function<Fact, T> resultFn) {

    assertNotClosed();
    InLockedOperation.assertNotInLockedOperation();

    Fact factToPublish = eventConverter.toFact(e);
    fc.publish(factToPublish);
    return resultFn.apply(factToPublish);
  }

  private void assertNotClosed() {
    if (closed.get()) {
      // ISE is correct here, as this is not supposed to happen
      throw new IllegalStateException("Already closed.");
    }
  }

  @Override
  public void publish(@NonNull List<EventObject> eventPojos) {
    publish(eventPojos, f -> null);
  }

  @Override
  public void publish(@NonNull Fact f) {
    assertNotClosed();
    InLockedOperation.assertNotInLockedOperation();

    fc.publish(f);
  }

  @Override
  public <T> T publish(@NonNull List<EventObject> e, @NonNull Function<List<Fact>, T> resultFn) {

    assertNotClosed();
    InLockedOperation.assertNotInLockedOperation();

    List<Fact> facts = e.stream().map(eventConverter::toFact).toList();
    fc.publish(facts);
    return resultFn.apply(facts);
  }

  @Override
  public <P extends ManagedProjection> void update(
      @NonNull P managedProjection, @NonNull Duration maxWaitTime) {

    assertNotClosed();

    log.trace("updating managed projection {}", managedProjection.getClass());
    factusMetrics.timed(
        TimedOperation.MANAGED_PROJECTION_UPDATE_DURATION,
        Tags.of(Tag.of(CLASS, managedProjection.getClass().getName())),
        () ->
            managedProjection.withLock(
                () ->
                    catchupProjection(
                        managedProjection, managedProjection.factStreamPosition(), null)));
  }

  @Override
  public <P extends SubscribedProjection> Subscription subscribeAndBlock(
      @NonNull P subscribedProjection) {
    return subscribeAndBlock(subscribedProjection, Duration.ofMinutes(5));
  }

  @Override
  public <P extends SubscribedProjection> Subscription subscribeAndBlock(
      @NonNull P subscribedProjection, @NonNull Duration retryWaitTime) {

    assertNotClosed();
    InLockedOperation.assertNotInLockedOperation();

    while (!closed.get()) {
      WriterToken token = subscribedProjection.acquireWriteToken(retryWaitTime);
      if (token != null) {
        log.info("Acquired writer token for {}", subscribedProjection.getClass());
        return subscribeWithToken(subscribedProjection, token);
      } else {
        log.trace(
            "failed to acquire writer token for {}. Will keep trying.",
            subscribedProjection.getClass());
      }
    }
    // this might be thrown in case of shutdown
    throw new FactusClosedException(
        "Factus is closed. Halting attempts to acquire a writer token.");
  }

  @SneakyThrows
  private <P extends SubscribedProjection> Subscription doSubscribe(
      @NonNull P subscribedProjection, @NonNull SubscriptionWriter writer) {
    Projector<P> handler = ehFactory.create(subscribedProjection);

    FactObserver fo =
        new AbstractFactObserver(subscribedProjection, PROGRESS_INTERVAL, factusMetrics) {

          FactStreamPosition lastPositionApplied;

          @Override
          public void onNextFacts(@NonNull List<Fact> elements) {
            writer.write(
                () -> {
                  handler.apply(elements);
                  lastPositionApplied = FactStreamPosition.from(Iterables.getLast(elements));
                });
          }

          @Override
          public void onCatchupSignal() {
            handler.onCatchup(lastPositionApplied);
            subscribedProjection.onCatchup();
          }

          @Override
          public void onComplete() {
            subscribedProjection.onComplete();
          }

          @Override
          public void onError(@NonNull Throwable exception) {
            subscribedProjection.onError(exception);
          }

          @Override
          public void onFastForward(@NonNull FactStreamPosition factIdToFfwdTo) {
            writer.write(
                () -> {
                  if (factIdToFfwdTo.isAfter(lastPositionApplied)) {
                    subscribedProjection.factStreamPosition(factIdToFfwdTo);
                  }
                });
          }
        };

    UUID stateOrNull =
        Optional.ofNullable(subscribedProjection.factStreamPosition())
            .map(FactStreamPosition::factId)
            .orElse(null);
    return fc.subscribe(
        configureFrom(
            SubscriptionRequest.follow(handler.createFactSpecs())
                .withDebugHintFrom(subscribedProjection.getClass()),
            subscribedProjection,
            stateOrNull),
        fo);
  }

  @Override
  @SneakyThrows
  public <P extends SnapshotProjection> @NonNull P fetch(Class<P> projectionClass) {
    return factusMetrics.timed(
        TimedOperation.FETCH_DURATION,
        Tags.of(Tag.of(CLASS, projectionClass.getName())),
        () -> dofetch(projectionClass));
  }

  @SneakyThrows
  private <P extends SnapshotProjection> P dofetch(Class<P> projectionClass) {
    assertNotClosed();

    // ugly, fix hierarchy?
    if (Aggregate.class.isAssignableFrom(projectionClass)) {
      throw new IllegalArgumentException(
          "Method confusion: UUID aggregateId is missing as a second parameter for aggregates");
    }

    ProjectionAndState<P> projectionAndState =
        projectionSnapshotRepository
            .findLatest(projectionClass)
            .orElseGet(
                () -> ProjectionAndState.of(ReflectionUtils.instantiate(projectionClass), null));

    // catchup
    P projection = projectionAndState.projectionInstance();
    UUID state =
        catchupProjection(
            projection,
            projectionAndState.lastFactIdApplied(),
            new IntervalSnapshotter<SnapshotProjection>(Duration.ofSeconds(30)) {
              @Override
              void createSnapshot(SnapshotProjection projection, UUID state) {
                projectionSnapshotRepository.store(projection, state);
              }
            });

    if (state != null) {
      // was updated during catchup
      projectionSnapshotRepository.store(projection, state);
    }
    return projection;
  }

  @Override
  @SneakyThrows
  @NonNull
  public <A extends Aggregate> Optional<A> find(
      @NonNull Class<A> aggregateClass, @NonNull UUID aggregateId) {
    return factusMetrics.timed(
        TimedOperation.FIND_DURATION,
        Tags.of(Tag.of(CLASS, aggregateClass.getName())),
        () -> doFind(aggregateClass, aggregateId));
  }

  @SneakyThrows
  private <A extends Aggregate> Optional<A> doFind(Class<A> aggregateClass, UUID aggregateId) {
    assertNotClosed();

    ProjectionAndState<A> projectionAndState =
        aggregateSnapshotRepository
            .findLatest(aggregateClass, aggregateId)
            .orElseGet(() -> ProjectionAndState.of(initial(aggregateClass, aggregateId), null));

    A aggregate = projectionAndState.projectionInstance();
    UUID state =
        catchupProjection(
            aggregate,
            projectionAndState.lastFactIdApplied(),
            new IntervalSnapshotter<Aggregate>(Duration.ofSeconds(30)) {
              @Override
              void createSnapshot(Aggregate projection, UUID state) {
                aggregateSnapshotRepository.store(aggregate, state);
              }
            });
    if (state != null) {
      aggregateSnapshotRepository.store(aggregate, state);
    } else {
      // special behavior for aggregates, if no event has ever been applied, we return empty
      if (projectionAndState.lastFactIdApplied() == null) {
        return Optional.empty();
      }
    }

    return Optional.of(aggregate);
  }

  private <P extends Projection> void catchupProjection(
      @NonNull P projection,
      FactStreamPosition stateOrNull,
      @Nullable BiConsumer<P, UUID> afterProcessing) {
    catchupProjection(
        projection,
        Optional.ofNullable(stateOrNull).map(FactStreamPosition::factId).orElse(null),
        afterProcessing);
  }

  /**
   * @return null if no fact was applied
   */
  @SneakyThrows
  @VisibleForTesting
  protected <P extends Projection> UUID catchupProjection(
      @NonNull P projection,
      @Nullable UUID stateOrNull,
      @Nullable BiConsumer<P, UUID> afterProcessing) {
    Projector<P> handler = ehFactory.create(projection);
    AtomicInteger factCount = new AtomicInteger(0);
    AtomicReference<FactStreamPosition> positionOfLastFactApplied = new AtomicReference<>();

    FactObserver fo =
        new AbstractFactObserver(projection, PROGRESS_INTERVAL, factusMetrics) {

          @Override
          public void onNextFacts(@NonNull List<Fact> elements) {
            handler.apply(elements);
            FactStreamPosition pos = FactStreamPosition.from(Iterables.getLast(elements));
            positionOfLastFactApplied.set(pos);

            if (afterProcessing != null) {
              afterProcessing.accept(projection, pos.factId());
            }
            factCount.incrementAndGet();
          }

          @Override
          public void onComplete() {
            flush();
            projection.onComplete();
          }

          @Override
          public void onCatchupSignal() {
            flush();
            handler.onCatchup(positionOfLastFactApplied.get());
            projection.onCatchup();
          }

          @Override
          public void onError(@NonNull Throwable exception) {
            flush();
            projection.onError(exception);
          }

          @Override
          public void onFastForward(@NonNull FactStreamPosition factIdToFfwdTo) {
            flush();

            FactStreamPosition factStreamPosition = positionOfLastFactApplied.get();
            if (factIdToFfwdTo.isAfter(factStreamPosition)) {
              if (projection instanceof FactStreamPositionAware aware) {
                aware.factStreamPosition(factIdToFfwdTo);
              }

              // only persist ffwd if we ever had a state or applied facts in this catchup
              if (stateOrNull != null || factStreamPosition != null) {
                positionOfLastFactApplied.set(factIdToFfwdTo);
              }
            }
          }
        };

    Collection<FactSpec> factSpecs = handler.createFactSpecs();

    // the sole purpose of this synchronization is to make sure that writes from the fact delivery
    // thread are guaranteed to be visible when leaving the block
    //
    synchronized (projection) {
      fc.subscribe(
              configureFrom(
                  SubscriptionRequest.catchup(factSpecs).withDebugHintFrom(projection.getClass()),
                  projection,
                  stateOrNull),
              fo)
          .awaitComplete();
    }
    return Optional.ofNullable(positionOfLastFactApplied.get())
        .map(FactStreamPosition::factId)
        .orElse(null);
  }

  private SubscriptionRequest configureFrom(
      SpecBuilder builder, Projection projection, @Nullable UUID savedPosition) {
    if (savedPosition != null) {
      return builder.from(savedPosition);
    }
    InitialPosition initialPosition = projection.initialPosition();
    return switch (initialPosition.mode()) {
      case FROM_SCRATCH -> builder.fromScratch();
      case FROM_NOW -> builder.fromNowOn();
      case FROM_FACT_ID -> builder.from(Objects.requireNonNull(initialPosition.factId()));
    };
  }

  @VisibleForTesting
  @SneakyThrows
  protected <A extends Aggregate> A initial(Class<A> aggregateClass, UUID aggregateId) {
    log.trace(
        "Creating initial aggregate version for {} with id {}",
        aggregateClass.getSimpleName(),
        aggregateId);
    A a = ReflectionUtils.instantiate(aggregateClass);
    AggregateUtil.aggregateId(a, aggregateId);
    return a;
  }

  @Override
  public void close() {
    log.debug("factus is being closed");
    boolean firstClose = !closed.getAndSet(true);
    List<SubscriptionWriter> closing;
    synchronized (writers) {
      closing = List.copyOf(writers);
    }
    if (firstClose) {
      for (var writer : closing) {
        if (writer.subscription != null) {
          tryCloseWriterResource(writer.subscription);
        }
        // Also handles subscriptions still being set up or whose close failed.
        writer.close();
      }
    }
    // Spring must wait for token release even if a callback already initiated shutdown.
    // A callback cannot wait for its own return.
    if (inWriterCallback.get() == null) {
      closing.forEach(SubscriptionWriter::awaitRelease);
    }
  }

  @Override
  public Fact toFact(@NonNull EventObject e) {
    return eventConverter.toFact(e);
  }

  @Override
  public <M extends ManagedProjection> Locked<M> withLockOn(@NonNull M managedProjection) {
    Projector<M> applier = ehFactory.create(managedProjection);
    Collection<FactSpec> specs = applier.createFactSpecs();
    return new Locked<>(fc, this, managedProjection, new ArrayList<>(specs), factusMetrics);
  }

  @Override
  public <A extends Aggregate> Locked<A> withLockOn(@NonNull Class<A> aggregateClass, UUID id) {
    A fresh =
        find(aggregateClass, id)
            .orElseThrow(
                () ->
                    new IllegalArgumentException(
                        "Aggregate %s with id %s does not exist."
                            .formatted(aggregateClass.getSimpleName(), id)));
    Projector<SnapshotProjection> snapshotProjectionEventApplier = ehFactory.create(fresh);
    Collection<FactSpec> specs = snapshotProjectionEventApplier.createFactSpecs();
    return new Locked<>(fc, this, fresh, new ArrayList<>(specs), factusMetrics);
  }

  @Override
  public <P extends SnapshotProjection> Locked<P> withLockOn(@NonNull Class<P> projectionClass) {
    P fresh = fetch(projectionClass);
    Projector<SnapshotProjection> snapshotProjectionEventApplier = ehFactory.create(fresh);
    Collection<FactSpec> specs = snapshotProjectionEventApplier.createFactSpecs();
    return new Locked<>(fc, this, fresh, specs, factusMetrics);
  }

  @Override
  public LockedOnSpecs withLockOn(@NonNull FactSpec spec, @NonNull FactSpec... additional) {
    LinkedList<FactSpec> l = new LinkedList<>();
    l.add(spec);
    if (additional != null) {
      l.addAll(Arrays.asList(additional));
    }
    return withLockOn(l);
  }

  @Override
  public LockedOnSpecs withLockOn(@NonNull List<FactSpec> specs) {
    Preconditions.checkArgument(!specs.isEmpty(), "Argument specs must not be empty");
    return new LockedOnSpecs(fc, this, specs, factusMetrics);
  }

  @Override
  public OptionalLong serialOf(@NonNull UUID factId) {
    return fc.serialOf(factId);
  }

  @Override
  public @NonNull FactCast factCast() {
    return fc;
  }

  private void tryCloseWriterResource(@NonNull AutoCloseable resource) {
    runInWriterCallback(
        () -> {
          try {
            log.trace("Closing AutoCloseable for class {}", resource.getClass());
            resource.close();
          } catch (Exception e) {
            log.warn("Error while closing AutoCloseable for {}", resource.getClass(), e);
          }
        });
  }

  private <P extends SubscribedProjection> Subscription subscribeWithToken(
      P projection, WriterToken token) {
    var writer = new SubscriptionWriter(token, projection.getClass());
    try {
      // Delivery can start before subscribe returns. Shutdown must see the writer by then.
      synchronized (writers) {
        if (closed.get()) {
          throw new FactusClosedException("Factus closed while acquiring the writer token.");
        }
        writers.add(writer);
      }

      Subscription subscription = doSubscribe(projection, writer);
      subscription.onClose(writer::close);
      synchronized (writers) {
        if (!closed.get()) {
          writer.subscription = subscription;
          return subscription;
        }
      }
      tryCloseWriterResource(subscription);
      throw new FactusClosedException("Factus closed during subscription setup.");
    } catch (RuntimeException | Error failure) {
      writer.close();
      throw failure;
    }
  }

  /**
   * Marks this thread so a callback that calls {@link #close()} cannot wait for its own return.
   * Closing a subscription can also close its token, so only the outermost callback clears the
   * marker. Other threads, including Spring's shutdown thread, still wait for token release.
   */
  private void runInWriterCallback(@NonNull Runnable action) {
    boolean outermost = inWriterCallback.get() == null;
    inWriterCallback.set(true);
    try {
      action.run();
    } finally {
      if (outermost) {
        inWriterCallback.remove();
      }
    }
  }

  abstract static class IntervalSnapshotter<P extends SnapshotProjection>
      implements BiConsumer<P, UUID> {

    private final Duration duration;
    private Instant nextSnapshot;

    IntervalSnapshotter(Duration duration) {
      this.duration = duration;
      nextSnapshot = Instant.now().plus(duration);
    }

    @Override
    public void accept(P projection, UUID uuid) {
      Instant now = Instant.now();
      if (now.isAfter(nextSnapshot)) {
        nextSnapshot = now.plus(duration);
        createSnapshot(projection, uuid);
      }
    }

    abstract void createSnapshot(P projection, UUID state);
  }

  /** Closing the transport can race with a callback that is still committing its transaction. */
  @RequiredArgsConstructor
  private final class SubscriptionWriter {
    private final WriterToken token;
    private final Class<?> projectionType;
    private final CountDownLatch released = new CountDownLatch(1);
    @Nullable private Subscription subscription;
    private boolean closing;
    private int activeWrites;

    void write(@NonNull Runnable action) {
      synchronized (this) {
        if (closing || closed.get()) {
          return;
        }
        activeWrites++;
      }

      try {
        runInWriterCallback(
            () -> {
              if (!token.isValid()) {
                throw new IllegalStateException("WriterToken is no longer valid.");
              }
              action.run();
            });
      } finally {
        boolean release;
        synchronized (this) {
          activeWrites--;
          release = closing && activeWrites == 0;
        }
        if (release) {
          releaseToken();
        }
      }
    }

    void close() {
      synchronized (this) {
        if (closing) {
          return;
        }
        closing = true;
        if (activeWrites > 0) {
          // The last write releases the token, even when the handler itself called close().
          return;
        }
      }
      releaseToken();
    }

    private void releaseToken() {
      try {
        tryCloseWriterResource(token);
      } finally {
        released.countDown();
        synchronized (writers) {
          writers.remove(this);
        }
      }
    }

    void awaitRelease() {
      while (!Uninterruptibles.awaitUninterruptibly(released, 30, TimeUnit.SECONDS)) {
        log.warn("Still waiting for the writer token for {} to be released", projectionType);
      }
    }
  }
}
