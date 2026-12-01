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
import static org.mockito.Mockito.*;

import io.micrometer.core.instrument.Tags;
import java.net.URI;
import java.net.URL;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.SneakyThrows;
import okhttp3.*;
import okhttp3.MediaType;
import okhttp3.Response.Builder;
import org.factcast.store.registry.NOPRegistryMetrics;
import org.factcast.store.registry.SchemaRegistryUnavailableException;
import org.factcast.store.registry.metrics.RegistryMetrics;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

public class HttpIndexFetcherTest {
  private HttpIndexFetcher uut;

  @Test
  void retriesMalformedIndexWithoutConditionalHeaders() throws Exception {
    OkHttpClient client = mock(OkHttpClient.class);
    Call call = mock(Call.class);
    when(client.newCall(any())).thenReturn(call);
    Request request = new Request.Builder().url("http://example.com/registry/index.json").build();
    when(call.execute())
        .thenReturn(indexResponse(request, "{", "new"))
        .thenReturn(indexResponse(request, "{}", "new"));
    uut =
        new HttpIndexFetcher(
            URI.create("http://example.com/registry/").toURL(), client, new NOPRegistryMetrics());

    assertThat(uut.fetchIndex()).isPresent();

    ArgumentCaptor<Request> requests = ArgumentCaptor.forClass(Request.class);
    verify(client, times(2)).newCall(requests.capture());
    assertThat(requests.getAllValues())
        .allSatisfy(
            sent ->
                assertThat(sent.headers().names())
                    .doesNotContain("If-None-Match", "If-Modified-Since"));
  }

  @Test
  void retriesMalformedUpdatedIndexWithoutConditionalHeaders() throws Exception {
    OkHttpClient client = mock(OkHttpClient.class);
    Call call = mock(Call.class);
    when(client.newCall(any())).thenReturn(call);
    Request request = new Request.Builder().url("http://example.com/registry/index.json").build();
    when(call.execute())
        .thenReturn(indexResponse(request, "{}", "old"))
        .thenReturn(indexResponse(request, "{", "new"))
        .thenReturn(indexResponse(request, "{}", "new"));
    uut =
        new HttpIndexFetcher(
            URI.create("http://example.com/registry/").toURL(), client, new NOPRegistryMetrics());

    assertThat(uut.fetchIndex()).isPresent();
    assertThat(uut.fetchIndex()).isPresent();

    ArgumentCaptor<Request> requests = ArgumentCaptor.forClass(Request.class);
    verify(client, times(3)).newCall(requests.capture());
    assertThat(requests.getAllValues())
        .allSatisfy(
            sent ->
                assertThat(sent.headers().names())
                    .doesNotContain("If-None-Match", "If-Modified-Since"));
  }

  private static Response indexResponse(Request request, String body, String validator) {
    return new Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .header("ETag", validator)
        .header("Last-Modified", validator)
        .body(ResponseBody.create(MediaType.parse("application/json"), body))
        .build();
  }

  @Test
  void fetchesIndexOnEveryRequestWithoutConditionalHeaders() throws Exception {
    AtomicInteger requests = new AtomicInteger();

    try (TestHttpServer s =
        new TestHttpServer(
            config ->
                config.routes.get(
                    "/registry/index.json",
                    ctx -> {
                      requests.incrementAndGet();
                      if (ctx.header("If-None-Match") != null
                          || ctx.header("If-Modified-Since") != null) {
                        ctx.status(304);
                      } else {
                        ctx.header("ETag", "\"revision-1\"");
                        ctx.header("Last-Modified", "Tue, 01 Dec 2026 10:00:00 GMT");
                        ctx.result("{}");
                      }
                    }))) {
      URL baseUrl = URI.create("http://localhost:" + s.port() + "/registry").toURL();
      uut = new HttpIndexFetcher(baseUrl, new NOPRegistryMetrics());
      assertThat(uut.fetchIndex()).isPresent();
      assertThat(uut.fetchIndex()).isPresent();
      assertThat(uut.fetchIndex()).isPresent();
      assertThat(requests.get()).isEqualTo(3);
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {304, 404})
  void rejectsUnexpectedStatusInsteadOfSkippingIndex(int status) throws Exception {
    var registryMetrics = mock(RegistryMetrics.class);

    try (TestHttpServer s =
        new TestHttpServer(
            config -> config.routes.get("/registry/index.json", ctx -> ctx.status(status)))) {
      URL baseUrl = URI.create("http://localhost:" + s.port() + "/registry").toURL();
      uut = new HttpIndexFetcher(baseUrl, registryMetrics);

      assertThatThrownBy(uut::fetchIndex).isInstanceOf(SchemaRegistryUnavailableException.class);

      verify(registryMetrics, atLeastOnce())
          .count(
              RegistryMetrics.EVENT.SCHEMA_REGISTRY_UNAVAILABLE,
              Tags.of(RegistryMetrics.TAG_STATUS_CODE_KEY, String.valueOf(status)));
    }
  }

  @SneakyThrows
  @Test
  void retries() {
    Call call = mock(Call.class);

    OkHttpClient client = mock(OkHttpClient.class);
    when(client.newCall(any())).thenReturn(call);

    uut =
        new HttpIndexFetcher(
            URI.create("http://ibm.com").toURL(), client, mock(RegistryMetrics.class));

    Request request = new Request.Builder().url("http://ibm.com").get().build();
    Response fail =
        new Builder()
            .code(503)
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .message("slow down, fella")
            .build();
    Response success =
        new Builder()
            .code(200)
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .message("ok")
            .body(
                ResponseBody.create(
                    MediaType.parse("application/json"),
                    "{\"schemes\": [], \"transformations\": []}"))
            .build();

    when(call.execute())
        .thenReturn(fail)
        .thenReturn(fail)
        .thenReturn(fail)
        .thenReturn(fail)
        .thenReturn(fail)
        .thenReturn(fail)
        .thenReturn(success);

    uut.fetchIndex();
  }
}
