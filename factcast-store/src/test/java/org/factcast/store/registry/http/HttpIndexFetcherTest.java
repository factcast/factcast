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
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.micrometer.core.instrument.Tags;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.net.URL;
import java.util.Date;
import java.util.Map;
import lombok.SneakyThrows;
import okhttp3.*;
import okhttp3.MediaType;
import okhttp3.Response.Builder;
import org.factcast.store.registry.NOPRegistryMetrics;
import org.factcast.store.registry.SchemaRegistryUnavailableException;
import org.factcast.store.registry.metrics.RegistryMetrics;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;

public class HttpIndexFetcherTest {
  private HttpIndexFetcher uut;

  @Test
  void retriesMalformedIndexWithoutCachingItsValidators() throws Exception {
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
  void keepsPreviousValidatorsWhenParsingAnUpdatedIndexFails() throws Exception {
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
    assertThat(requests.getAllValues().get(2).headers())
        .isEqualTo(requests.getAllValues().get(1).headers());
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
  void testFetchUsesIfModifiedSince() throws Exception {

    String etag = "123";
    String since = new Date().toString();

    try (TestHttpServer s =
        new TestHttpServer(
            config ->
                config.routes.get(
                    "/registry/index.json",
                    ctx -> {
                      Map<String, String> headers = ctx.headerMap();
                      String etagHeader = headers.get(ValidationConstants.HTTPHEADER_IF_NONE_MATCH);
                      String sinceHeader =
                          headers.get(ValidationConstants.HTTPHEADER_IF_MODIFIED_SINCE);

                      if (etag.equals(etagHeader) && since.equals(sinceHeader)) {
                        ctx.res().setStatus(304);
                      } else {
                        HttpServletResponse res = ctx.res();
                        res.setStatus(200);
                        res.getOutputStream()
                            .write(
                                ("\n"
                                        + "{\"schemes\":[{\"id\":\"namespaceA/eventA/1/schema.json\",\"ns\":\"namespaceA\",\"type\":\"eventA\",\"version\":1,\"hash\":\"84e69a2d3e3d195abb986aad22b95ffd\"},{\"id\":\"namespaceA/eventA/2/schema.json\",\"ns\":\"namespaceA\",\"type\":\"eventA\",\"version\":2,\"hash\":\"24d48268356e3cb7ac2f148850e4aac1\"}]}")
                                    .getBytes());
                        res.addHeader(ValidationConstants.HTTPHEADER_E_TAG, etag);
                        res.addHeader(ValidationConstants.HTTPHEADER_LAST_MODIFIED, since);
                      }
                    }))) {
      URL baseUrl = URI.create("http://localhost:" + s.port() + "/registry").toURL();
      uut = new HttpIndexFetcher(baseUrl, new NOPRegistryMetrics());
      assertTrue(uut.fetchIndex().isPresent());
      assertFalse(uut.fetchIndex().isPresent());
      assertFalse(uut.fetchIndex().isPresent());
    }
  }

  @Test
  void testThrowsExceptionOn404() throws Exception {
    var registryMetrics = mock(RegistryMetrics.class);

    try (TestHttpServer s =
        new TestHttpServer(
            config -> config.routes.get("/registry/index.json", ctx -> ctx.res().setStatus(404)))) {
      URL baseUrl = URI.create("http://localhost:" + s.port() + "/registry").toURL();
      uut = new HttpIndexFetcher(baseUrl, registryMetrics);

      assertThrows(SchemaRegistryUnavailableException.class, () -> uut.fetchIndex());

      verify(registryMetrics, atLeastOnce())
          .count(
              RegistryMetrics.EVENT.SCHEMA_REGISTRY_UNAVAILABLE,
              Tags.of(RegistryMetrics.TAG_STATUS_CODE_KEY, "404"));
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
