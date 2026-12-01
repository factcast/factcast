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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.factcast.store.StoreConfigurationProperties;
import org.factcast.store.registry.NOPRegistryMetrics;
import org.factcast.store.registry.SchemaRegistryUnavailableException;
import org.factcast.store.registry.transformation.store.InMemTransformationStoreImpl;
import org.factcast.store.registry.validation.schema.SchemaKey;
import org.factcast.store.registry.validation.schema.store.InMemSchemaStoreImpl;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class HttpSchemaRegistryRetryTest {
  @ParameterizedTest
  @CsvSource({
    "false, false, ETag, If-None-Match",
    "false, true, ETag, If-None-Match",
    "true, false, ETag, If-None-Match",
    "true, true, ETag, If-None-Match",
    "false, false, Last-Modified, If-Modified-Since",
    "false, true, Last-Modified, If-Modified-Since",
    "true, false, Last-Modified, If-Modified-Since",
    "true, true, Last-Modified, If-Modified-Since"
  })
  void retriesFailedSchemaDownloadEvenWhenIndexIsUnchanged(
      boolean useArchiveFetcher,
      boolean initialFailure,
      String responseHeader,
      String requestHeader)
      throws Exception {
    String validator =
        responseHeader.equals("ETag") ? "\"revision-1\"" : "Tue, 01 Dec 2026 10:00:00 GMT";
    String index =
        "{\"schemes\":[{\"id\":\"ns/type/1/schema.json\",\"ns\":\"ns\",\"type\":\"type\",\"version\":1,\"hash\":\"abc\"}]}";
    AtomicBoolean schemaAvailable = new AtomicBoolean();
    AtomicInteger schemaRequests = new AtomicInteger();
    AtomicInteger conditionalIndexRequests = new AtomicInteger();

    try (TestHttpServer server =
        new TestHttpServer(
            config -> {
              config.routes.get("/registry/registry.zip", ctx -> ctx.status(404));
              config.routes.get(
                  "/registry/index.json",
                  ctx -> {
                    if (validator.equals(ctx.header(requestHeader))) {
                      conditionalIndexRequests.incrementAndGet();
                      ctx.status(304);
                    } else {
                      ctx.header(responseHeader, validator);
                      ctx.res().getOutputStream().write(index.getBytes(StandardCharsets.UTF_8));
                    }
                  });
              config.routes.get(
                  "/registry/ns/type/1/schema.json",
                  ctx -> {
                    schemaRequests.incrementAndGet();
                    if (schemaAvailable.get()) {
                      ctx.result("{}");
                    } else {
                      ctx.status(503);
                    }
                  });
            })) {
      var metrics = new NOPRegistryMetrics();
      var schemaStore = new InMemSchemaStoreImpl(metrics);
      var transformationStore = new InMemTransformationStoreImpl(metrics);
      var properties = new StoreConfigurationProperties().setPersistentRegistry(true);
      var lockProvider = mock(LockProvider.class);
      if (initialFailure) {
        when(lockProvider.lock(any())).thenReturn(Optional.of(mock(SimpleLock.class)));
      }
      var baseUrl = URI.create("http://localhost:" + server.port() + "/registry/").toURL();
      var registry =
          useArchiveFetcher
              ? new HttpSchemaRegistry(
                  baseUrl, schemaStore, transformationStore, metrics, properties, lockProvider)
              : new HttpSchemaRegistry(
                  schemaStore,
                  transformationStore,
                  new HttpIndexFetcher(baseUrl, metrics),
                  new HttpRegistryFileFetcher(baseUrl, metrics),
                  metrics,
                  properties,
                  lockProvider);
      var key = SchemaKey.of("ns", "type", 1);

      if (initialFailure) {
        registry.fetchInitial();
      } else {
        assertThatThrownBy(registry::refresh)
            .isInstanceOf(SchemaRegistryUnavailableException.class);
      }
      assertThat(schemaStore.get(key)).isEmpty();

      schemaAvailable.set(true);
      registry.refresh();

      assertThat(schemaStore.get(key)).hasValue("{}");
      assertThat(conditionalIndexRequests.get()).isZero();
      int requestsAfterRecovery = schemaRequests.get();

      registry.refresh();

      assertThat(conditionalIndexRequests.get()).isEqualTo(1);
      assertThat(schemaRequests.get()).isEqualTo(requestsAfterRecovery);
    }
  }
}
