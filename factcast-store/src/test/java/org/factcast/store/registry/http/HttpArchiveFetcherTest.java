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
package org.factcast.store.registry.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.factcast.store.StoreConfigurationProperties;
import org.factcast.store.registry.InitialRegistryFetchFailed;
import org.factcast.store.registry.NOPRegistryMetrics;
import org.factcast.store.registry.SchemaRegistryUnavailableException;
import org.factcast.store.registry.metrics.RegistryMetrics;
import org.factcast.store.registry.metrics.RegistryMetricsImpl;
import org.factcast.store.registry.transformation.TransformationKey;
import org.factcast.store.registry.transformation.store.InMemTransformationStoreImpl;
import org.factcast.store.registry.validation.schema.SchemaKey;
import org.factcast.store.registry.validation.schema.SchemaSource;
import org.factcast.store.registry.validation.schema.SchemaStore;
import org.factcast.store.registry.validation.schema.store.InMemSchemaStoreImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.retry.backoff.ThreadWaitSleeper;

class HttpArchiveFetcherTest {
  private static final int MAX_ATTEMPTS = 10;
  private static final String LAST_MODIFIED = "Tue, 01 Dec 2026 10:00:00 GMT";
  private static final String INDEX =
      "{\"schemes\":[{\"id\":\"ns/type/1/schema.json\",\"ns\":\"ns\",\"type\":\"type\",\"version\":1,\"hash\":\"abc\"}],\"transformations\":[{\"id\":\"ns/type/1-2/transform.js\",\"ns\":\"ns\",\"type\":\"type\",\"from\":1,\"to\":2,\"hash\":\"def\"}]}";
  private static final String SCHEMA = "{}";
  private static final String TRANSFORMATION = "function transform(event) { return event; }";

  @ParameterizedTest
  @CsvSource({
    "http://example.com, http://example.com/registry.zip",
    "http://example.com/, http://example.com/registry.zip",
    "http://example.com/registry, http://example.com/registry/registry.zip",
    "http://example.com/registry/, http://example.com/registry/registry.zip",
    "https://example.com, https://example.com/registry.zip",
    "https://example.com/, https://example.com/registry.zip",
    "https://example.com/registry?branch=main, https://example.com/registry/registry.zip?branch=main",
    "https://example.com:8443/nested/registry, https://example.com:8443/nested/registry/registry.zip",
    "https://example.com:8443/nested/registry/, https://example.com:8443/nested/registry/registry.zip"
  })
  void createsArchiveUrlPreservingProtocolHostPortAndBasePath(String base, String expected)
      throws Exception {
    OkHttpClient client = mock(OkHttpClient.class);
    Call call = mock(Call.class);
    when(client.newCall(any())).thenReturn(call);
    when(call.execute())
        .thenReturn(
            new Response.Builder()
                .request(new Request.Builder().url(expected).build())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(
                    ResponseBody.create(
                        MediaType.parse("application/zip"),
                        zip(Map.of("index.json", "{\"schemes\":[],\"transformations\":[]}"))))
                .build());
    HttpArchiveFetcher fetcher =
        new HttpArchiveFetcher(URI.create(base).toURL(), client, new NOPRegistryMetrics());

    try {
      assertThat(fetcher.fetchIndex()).isPresent();

      ArgumentCaptor<Request> request = ArgumentCaptor.forClass(Request.class);
      verify(client).newCall(request.capture());
      assertThat(request.getValue().url().toString()).isEqualTo(expected);
    } finally {
      fetcher.endFetch();
    }
  }

  @Test
  void okHttpRetries503WithRetryAfterZeroWithinOneCall() throws Exception {
    assertSuccessfulRetry("0", 1, 1);
  }

  @Test
  void okHttpRetriesEach503WithRetryAfterZeroOncePerSpringAttempt() throws Exception {
    // Three calls each receive two 503s, then the fourth call gets the archive.
    assertSuccessfulRetry("0", 6, 4);
  }

  @Test
  void springRetries503WithoutRetryAfterAcrossOkHttpCalls() throws Exception {
    assertSuccessfulRetry(null, 6, 7);
  }

  private static void assertSuccessfulRetry(String retryAfter, int failures, int expectedCalls)
      throws Exception {
    byte[] archive = zip(Map.of("index.json", "{}"));
    AtomicInteger requests = new AtomicInteger();
    AtomicInteger calls = new AtomicInteger();
    OkHttpClient client =
        ValidationConstants.OK_HTTP
            .newBuilder()
            // Application interceptors run once per call, even when OkHttp retries the request.
            .addInterceptor(
                chain -> {
                  calls.incrementAndGet();
                  return chain.proceed(chain.request());
                })
            .build();

    try (TestHttpServer server =
        new TestHttpServer(
            config ->
                config.routes.get(
                    "/registry/registry.zip",
                    ctx -> {
                      if (requests.incrementAndGet() <= failures) {
                        if (retryAfter != null) {
                          ctx.header("Retry-After", retryAfter);
                        }
                        ctx.status(503);
                      } else {
                        ctx.res().getOutputStream().write(archive);
                      }
                    }))) {
      var fetcher =
          new HttpArchiveFetcher(
              URI.create("http://localhost:" + server.port() + "/registry/").toURL(),
              client,
              new NOPRegistryMetrics());
      try {
        assertThat(fetcher.fetchIndex()).isPresent();
        assertThat(calls.get()).isEqualTo(expectedCalls);
        assertThat(requests.get()).isEqualTo(failures + 1);
      } finally {
        fetcher.endFetch();
      }
    }
  }

  @Test
  void skipsStoresOnRefreshWhenArchiveHasNotChanged() throws Exception {
    AtomicInteger archiveRequests = new AtomicInteger();
    AtomicInteger indexRequests = new AtomicInteger();
    AtomicInteger schemaRequests = new AtomicInteger();
    AtomicInteger transformationRequests = new AtomicInteger();
    byte[] archive =
        zip(
            Map.of(
                "index.json", INDEX,
                "ns/type/1/schema.json", SCHEMA,
                "ns/type/1-2/transform.js", TRANSFORMATION));

    try (TestHttpServer server =
        server(
            archive, 200, archiveRequests, indexRequests, schemaRequests, transformationRequests)) {
      var metrics = new NOPRegistryMetrics();
      var schemaStore = spy(new InMemSchemaStoreImpl(metrics));
      var transformationStore = spy(new InMemTransformationStoreImpl(metrics));
      HttpSchemaRegistry registry =
          new HttpSchemaRegistryFactory(mock(LockProvider.class))
              .createInstance(
                  "http://localhost:" + server.port() + "/registry/",
                  schemaStore,
                  transformationStore,
                  metrics,
                  new StoreConfigurationProperties().setPersistentRegistry(false));
      registry.fetchInitial();

      assertEquals(1, archiveRequests.get());
      assertEquals(0, indexRequests.get());
      assertEquals(0, schemaRequests.get());
      assertEquals(0, transformationRequests.get());
      assertTrue(registry.get(SchemaKey.of("ns", "type", 1)).isPresent());
      assertEquals(1, registry.get(TransformationKey.of("ns", "type")).size());

      clearInvocations(schemaStore, transformationStore);
      registry.refresh();
      assertEquals(2, archiveRequests.get());
      assertEquals(0, indexRequests.get());
      assertEquals(0, schemaRequests.get());
      assertEquals(0, transformationRequests.get());
      verifyNoInteractions(schemaStore, transformationStore);
    }
  }

  @Test
  void blocksScheduledRefreshWhileAcquiringInitialFetchLock() throws Exception {
    CountDownLatch initialFetchAcquiringLock = new CountDownLatch(1);
    CountDownLatch releaseInitialFetch = new CountDownLatch(1);
    LockProvider lockProvider = mock(LockProvider.class);
    when(lockProvider.lock(any()))
        .thenAnswer(
            invocation -> {
              initialFetchAcquiringLock.countDown();
              assertThat(releaseInitialFetch.await(10, TimeUnit.SECONDS)).isTrue();
              return Optional.empty();
            });

    AtomicInteger archiveRequests = new AtomicInteger();
    AtomicInteger indexRequests = new AtomicInteger();
    AtomicInteger schemaRequests = new AtomicInteger();
    AtomicInteger transformationRequests = new AtomicInteger();
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try (TestHttpServer server =
        server(
            zip(
                Map.of(
                    "index.json", INDEX,
                    "ns/type/1/schema.json", SCHEMA,
                    "ns/type/1-2/transform.js", TRANSFORMATION)),
            200,
            archiveRequests,
            indexRequests,
            schemaRequests,
            transformationRequests)) {
      RegistryMetrics metrics = new NOPRegistryMetrics();
      HttpSchemaRegistry registry =
          new HttpSchemaRegistry(
              URI.create("http://localhost:" + server.port() + "/registry/").toURL(),
              new InMemSchemaStoreImpl(metrics),
              new InMemTransformationStoreImpl(metrics),
              metrics,
              new StoreConfigurationProperties().setPersistentRegistry(true),
              lockProvider);

      var initialFetch = executor.submit(registry::fetchInitial);
      assertThat(initialFetchAcquiringLock.await(5, TimeUnit.SECONDS)).isTrue();

      // The HTTP registry must hold the mutex while acquiring the initial fetch lock too.
      AtomicReference<Thread> refreshThread = new AtomicReference<>();
      var refresh =
          executor.submit(
              () -> {
                refreshThread.set(Thread.currentThread());
                registry.refresh();
              });
      await()
          .atMost(Duration.ofSeconds(5))
          .untilAsserted(
              () ->
                  assertThat(refreshThread.get())
                      .isNotNull()
                      .extracting(Thread::getState)
                      .isEqualTo(Thread.State.BLOCKED));
      assertThat(refresh.isDone()).isFalse();
      assertThat(archiveRequests.get()).isZero();
      assertThat(indexRequests.get()).isZero();

      releaseInitialFetch.countDown();
      initialFetch.get(5, TimeUnit.SECONDS);
      refresh.get(5, TimeUnit.SECONDS);

      // The refresh must run after the initial fetch releases the mutex.
      assertThat(archiveRequests.get()).isEqualTo(1);
      assertThat(indexRequests.get()).isZero();
      assertThat(schemaRequests.get()).isZero();
      assertThat(transformationRequests.get()).isZero();
    } finally {
      releaseInitialFetch.countDown();
      executor.shutdownNow();
      assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
    }
  }

  @Test
  void rejectsMissingOrInvalidArchiveWithoutFetchingIndividualFiles() throws Exception {
    assertArchiveFailure(null, 404);
    assertArchiveFailure(null, 304);
    assertArchiveFailure("not a zip".getBytes(StandardCharsets.UTF_8), 200);
    assertArchiveFailure(zip(Map.of("index.json", INDEX)), 200);
    assertArchiveFailure(zip(Map.of("../outside", "unsafe", "index.json", INDEX)), 200);
  }

  @Test
  void newRegistryFetchesArchiveEvenWhenStoreIsNotEmpty() throws Exception {
    AtomicInteger archiveRequests = new AtomicInteger();
    AtomicInteger indexRequests = new AtomicInteger();
    AtomicInteger schemaRequests = new AtomicInteger();
    AtomicInteger transformationRequests = new AtomicInteger();
    byte[] archive =
        zip(
            Map.of(
                "index.json", INDEX,
                "ns/type/1/schema.json", SCHEMA,
                "ns/type/1-2/transform.js", TRANSFORMATION));
    try (TestHttpServer server =
        server(
            archive, 200, archiveRequests, indexRequests, schemaRequests, transformationRequests)) {
      RegistryMetrics metrics = new NOPRegistryMetrics();
      InMemSchemaStoreImpl schemaStore = new InMemSchemaStoreImpl(metrics);
      // same id and hash as in INDEX, so this schema is unchanged
      schemaStore.register(
          new SchemaSource("ns/type/1/schema.json", "abc", "ns", "type", 1), SCHEMA);

      registry(server, schemaStore, metrics).fetchInitial();
      registry(server, schemaStore, metrics).fetchInitial();

      assertEquals(2, archiveRequests.get());
      assertEquals(0, indexRequests.get());
      assertEquals(0, schemaRequests.get());
      assertEquals(0, transformationRequests.get());
    }
  }

  @Test
  void fetchesEveryTimeWhenServerDoesNotProvideLastModified() throws Exception {
    byte[] archive = zip(Map.of("index.json", "{}"));
    List<String> conditions = new CopyOnWriteArrayList<>();
    try (TestHttpServer server =
        new TestHttpServer(
            config ->
                config.routes.get(
                    "/registry/registry.zip",
                    ctx -> {
                      conditions.add(ctx.header("If-Modified-Since"));
                      ctx.res().getOutputStream().write(archive);
                    }))) {
      HttpSchemaRegistry registry = registry(server);

      registry.fetchInitial();
      registry.refresh();

      assertThat(conditions).containsExactly(null, null);
    }
  }

  @Test
  void dropsPreviousCheckpointWhenNewArchiveHasNoLastModified() throws Exception {
    byte[] archive = zip(Map.of("index.json", "{}"));
    List<String> conditions = new CopyOnWriteArrayList<>();
    try (TestHttpServer server =
        new TestHttpServer(
            config ->
                config.routes.get(
                    "/registry/registry.zip",
                    ctx -> {
                      conditions.add(ctx.header("If-Modified-Since"));
                      if (conditions.size() == 1) {
                        ctx.header("Last-Modified", LAST_MODIFIED);
                      }
                      ctx.res().getOutputStream().write(archive);
                    }))) {
      HttpSchemaRegistry registry = registry(server);

      registry.fetchInitial();
      registry.refresh();
      registry.refresh();

      assertThat(conditions).containsExactly(null, LAST_MODIFIED, null);
    }
  }

  @Test
  void retriesMissingArchiveAndCheckpointsOnlyAfterRecovery() throws Exception {
    AtomicReference<byte[]> archive = new AtomicReference<>();
    List<String> conditions = new CopyOnWriteArrayList<>();
    var meters = new SimpleMeterRegistry();
    try (TestHttpServer server =
        new TestHttpServer(
            config ->
                config.routes.get(
                    "/registry/registry.zip",
                    ctx -> {
                      String condition = ctx.header("If-Modified-Since");
                      conditions.add(condition);
                      ctx.header("Last-Modified", LAST_MODIFIED);
                      if (archive.get() == null) {
                        ctx.status(404);
                      } else if (LAST_MODIFIED.equals(condition)) {
                        ctx.status(304);
                      } else {
                        ctx.res().getOutputStream().write(archive.get());
                      }
                    }))) {
      var metrics = new RegistryMetricsImpl(meters);
      HttpSchemaRegistry registry = registry(server, new InMemSchemaStoreImpl(metrics), metrics);

      assertThatThrownBy(registry::fetchInitial).isInstanceOf(InitialRegistryFetchFailed.class);
      var fetchTimer =
          meters.get("factcast.registry.timer").tag("name", "fetchRegistryFile").timer();
      assertThat(fetchTimer.count()).isEqualTo(MAX_ATTEMPTS);
      assertThat(conditions).hasSize(MAX_ATTEMPTS).containsOnlyNulls();
      conditions.clear();

      archive.set(
          zip(
              Map.of(
                  "index.json", INDEX,
                  "ns/type/1/schema.json", SCHEMA,
                  "ns/type/1-2/transform.js", TRANSFORMATION)));
      registry.refresh();
      assertThat(fetchTimer.count()).isEqualTo(MAX_ATTEMPTS + 1);
      registry.refresh();

      assertThat(fetchTimer.count()).isEqualTo(MAX_ATTEMPTS + 2);
      assertThat(
              meters
                  .get("factcast.registry.meter")
                  .tag("name", "registryFileFetchFailed")
                  .counters())
          .singleElement()
          .satisfies(
              counter -> {
                assertThat(counter.getId().getTag("code")).isEqualTo("404");
                assertThat(counter.count()).isEqualTo(MAX_ATTEMPTS);
              });
      assertThat(conditions).containsExactly(null, LAST_MODIFIED);
      assertThat(registry.get(SchemaKey.of("ns", "type", 1))).isPresent();
      assertThat(registry.get(TransformationKey.of("ns", "type"))).hasSize(1);
    }
  }

  @Test
  void retainsAppliedCheckpointWhenNewArchiveIsInvalid() throws Exception {
    String updated = "Tue, 01 Dec 2026 11:00:00 GMT";
    AtomicReference<String> modified = new AtomicReference<>(LAST_MODIFIED);
    AtomicReference<byte[]> archive = new AtomicReference<>(zip(Map.of("index.json", "{}")));
    List<String> conditions = new CopyOnWriteArrayList<>();
    try (TestHttpServer server =
        new TestHttpServer(
            config ->
                config.routes.get(
                    "/registry/registry.zip",
                    ctx -> {
                      String condition = ctx.header("If-Modified-Since");
                      conditions.add(condition);
                      if (modified.get().equals(condition)) {
                        ctx.status(304);
                      } else {
                        ctx.header("Last-Modified", modified.get());
                        ctx.res().getOutputStream().write(archive.get());
                      }
                    }))) {
      HttpSchemaRegistry registry = registry(server);
      registry.refresh();
      assertThat(conditions).hasSize(1).containsOnlyNulls();
      conditions.clear();
      modified.set(updated);
      archive.set("not a zip".getBytes(StandardCharsets.UTF_8));

      assertThatThrownBy(registry::refresh).isInstanceOf(SchemaRegistryUnavailableException.class);
      assertThat(conditions).hasSize(MAX_ATTEMPTS).containsOnly(LAST_MODIFIED);
      conditions.clear();

      archive.set(zip(Map.of("index.json", "{}")));
      registry.refresh();
      registry.refresh();

      assertThat(conditions).containsExactly(LAST_MODIFIED, updated);
    }
  }

  @ParameterizedTest
  @CsvSource({"false", "true"})
  void advancesCheckpointOnlyAfterUpdatedArchiveIsFullyApplied(boolean initialFailure)
      throws Exception {
    String updated = "Tue, 01 Dec 2026 11:00:00 GMT";
    AtomicReference<String> modified = new AtomicReference<>(LAST_MODIFIED);
    AtomicReference<byte[]> archive = new AtomicReference<>(zip(Map.of("index.json", "{}")));
    List<String> conditions = new CopyOnWriteArrayList<>();
    AtomicInteger downloads = new AtomicInteger();
    try (TestHttpServer server =
        new TestHttpServer(
            config ->
                config.routes.get(
                    "/registry/registry.zip",
                    ctx -> {
                      String condition = ctx.header("If-Modified-Since");
                      conditions.add(condition);
                      if (modified.get().equals(condition)) {
                        ctx.status(304);
                      } else {
                        downloads.incrementAndGet();
                        ctx.header("Last-Modified", modified.get());
                        ctx.res().getOutputStream().write(archive.get());
                      }
                    }))) {
      var metrics = new NOPRegistryMetrics();
      var schemaStore = new InMemSchemaStoreImpl(metrics);
      var transformationStore = spy(new InMemTransformationStoreImpl(metrics));
      doThrow(new IllegalStateException("store unavailable"))
          .doCallRealMethod()
          .when(transformationStore)
          .store(any(), any());
      var lockProvider = mock(LockProvider.class);
      if (initialFailure) {
        when(lockProvider.lock(any())).thenReturn(Optional.of(mock(SimpleLock.class)));
      }
      var registry =
          new HttpSchemaRegistry(
              URI.create("http://localhost:" + server.port() + "/registry/").toURL(),
              schemaStore,
              transformationStore,
              metrics,
              new StoreConfigurationProperties().setPersistentRegistry(true),
              lockProvider);
      registry.refresh();
      modified.set(updated);
      archive.set(
          zip(
              Map.of(
                  "index.json", INDEX,
                  "ns/type/1/schema.json", SCHEMA,
                  "ns/type/1-2/transform.js", TRANSFORMATION)));

      if (initialFailure) {
        registry.fetchInitial();
      } else {
        assertThatThrownBy(registry::refresh)
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("store unavailable");
      }
      assertThat(schemaStore.get(SchemaKey.of("ns", "type", 1))).hasValue(SCHEMA);
      assertThat(transformationStore.get(TransformationKey.of("ns", "type"))).isEmpty();

      registry.refresh();
      registry.refresh();

      assertThat(transformationStore.get(TransformationKey.of("ns", "type"))).hasSize(1);
      assertThat(conditions).containsExactly(null, LAST_MODIFIED, LAST_MODIFIED, updated);
      assertThat(downloads.get()).isEqualTo(3);
    }
  }

  private static void assertArchiveFailure(byte[] archive, int status) throws Exception {
    AtomicInteger archiveRequests = new AtomicInteger();
    AtomicInteger indexRequests = new AtomicInteger();
    AtomicInteger schemaRequests = new AtomicInteger();
    AtomicInteger transformationRequests = new AtomicInteger();
    try (TestHttpServer server =
        server(
            archive,
            status,
            archiveRequests,
            indexRequests,
            schemaRequests,
            transformationRequests)) {
      HttpSchemaRegistry registry = registry(server);

      assertThatThrownBy(registry::fetchInitial).isInstanceOf(InitialRegistryFetchFailed.class);
      assertThat(archiveRequests.get()).isEqualTo(MAX_ATTEMPTS);
      assertThatThrownBy(registry::refresh).isInstanceOf(SchemaRegistryUnavailableException.class);

      assertThat(archiveRequests.get()).isEqualTo(2 * MAX_ATTEMPTS);
      assertThat(indexRequests.get()).isZero();
      assertThat(schemaRequests.get()).isZero();
      assertThat(transformationRequests.get()).isZero();
      assertThat(registry.get(SchemaKey.of("ns", "type", 1))).isEmpty();
      assertThat(registry.get(TransformationKey.of("ns", "type"))).isEmpty();
    }
  }

  private static HttpSchemaRegistry registry(TestHttpServer server) throws Exception {
    RegistryMetrics metrics = new NOPRegistryMetrics();
    return registry(server, new InMemSchemaStoreImpl(metrics), metrics);
  }

  private static HttpSchemaRegistry registry(
      TestHttpServer server, SchemaStore schemaStore, RegistryMetrics metrics) throws Exception {
    StoreConfigurationProperties properties =
        new StoreConfigurationProperties().setPersistentRegistry(false);
    // Keep the retry policy active without sleeping between repeated failures.
    try (var ignored = mockConstruction(ThreadWaitSleeper.class)) {
      return new HttpSchemaRegistry(
          URI.create("http://localhost:" + server.port() + "/registry/").toURL(),
          schemaStore,
          new InMemTransformationStoreImpl(metrics),
          metrics,
          properties,
          mock(LockProvider.class));
    }
  }

  private static TestHttpServer server(
      byte[] archive,
      int archiveStatus,
      AtomicInteger archiveRequests,
      AtomicInteger indexRequests,
      AtomicInteger schemaRequests,
      AtomicInteger transformationRequests) {
    return new TestHttpServer(
        config -> {
          config.routes.get(
              "/registry/registry.zip",
              ctx -> {
                archiveRequests.incrementAndGet();
                if (archiveStatus == 200 && LAST_MODIFIED.equals(ctx.header("If-Modified-Since"))) {
                  ctx.status(304);
                  return;
                }
                ctx.res().setStatus(archiveStatus);
                ctx.header("Last-Modified", LAST_MODIFIED);
                if (archive != null) {
                  ctx.res().getOutputStream().write(archive);
                }
              });
          config.routes.get(
              "/registry/index.json",
              ctx -> {
                indexRequests.incrementAndGet();
                ctx.res().getOutputStream().write(INDEX.getBytes(StandardCharsets.UTF_8));
              });
          config.routes.get(
              "/registry/ns/type/1/schema.json",
              ctx -> {
                schemaRequests.incrementAndGet();
                ctx.res().getOutputStream().write(SCHEMA.getBytes(StandardCharsets.UTF_8));
              });
          config.routes.get(
              "/registry/ns/type/1-2/transform.js",
              ctx -> {
                transformationRequests.incrementAndGet();
                ctx.res().getOutputStream().write(TRANSFORMATION.getBytes(StandardCharsets.UTF_8));
              });
        });
  }

  private static byte[] zip(Map<String, String> files) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream archive = new ZipOutputStream(bytes)) {
      for (Map.Entry<String, String> file : files.entrySet()) {
        archive.putNextEntry(new ZipEntry(file.getKey()));
        archive.write(file.getValue().getBytes(StandardCharsets.UTF_8));
        archive.closeEntry();
      }
    }
    return bytes.toByteArray();
  }
}
