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

import com.google.common.annotations.VisibleForTesting;
import io.micrometer.core.instrument.Tags;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.Optional;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.factcast.store.registry.IndexFetcher;
import org.factcast.store.registry.RegistryIndex;
import org.factcast.store.registry.SchemaRegistryUnavailableException;
import org.factcast.store.registry.metrics.RegistryMetrics;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.retry.support.RetryTemplateBuilder;

@Slf4j
public class HttpIndexFetcher implements IndexFetcher {

  private final OkHttpClient client;

  private final RegistryMetrics registryMetrics;

  private final RetryTemplate retry =
      new RetryTemplateBuilder()
          .retryOn(SchemaRegistryUnavailableException.class)
          .exponentialBackoff(50, 1.5, 500)
          .maxAttempts(10)
          .build();

  public HttpIndexFetcher(@NonNull URL baseUrl, @NonNull RegistryMetrics registryMetrics) {
    this(baseUrl, ValidationConstants.OK_HTTP, registryMetrics);
  }

  @VisibleForTesting
  protected HttpIndexFetcher(
      @NonNull URL baseUrl,
      @NonNull OkHttpClient client,
      @NonNull RegistryMetrics registryMetrics) {
    this.client = client;
    schemaRegistryUrl = baseUrl;
    this.registryMetrics = registryMetrics;
  }

  private final URL schemaRegistryUrl;

  @Override
  public Optional<RegistryIndex> fetchIndex() {
    return retry.execute(
        ctx -> {
          try {
            URL indexUrl = createIndexUrl(schemaRegistryUrl);

            // Fetch every time so failed processing is retried even when the index is unchanged.
            Request request = new Request.Builder().url(indexUrl).build();
            log.debug("Fetching index from {}", request.url());
            try (Response response = client.newCall(request).execute()) {

              if (response.code() != ValidationConstants.HTTP_OK) {
                registryMetrics.count(
                    RegistryMetrics.EVENT.SCHEMA_REGISTRY_UNAVAILABLE,
                    Tags.of(RegistryMetrics.TAG_STATUS_CODE_KEY, String.valueOf(response.code())));

                throw new SchemaRegistryUnavailableException(
                    request.url().toString(), response.code(), response.message());
              }

              return Optional.of(
                  ValidationConstants.JACKSON.readValue(
                      response.body().string(), RegistryIndex.class));
            }

          } catch (Exception e) {
            registryMetrics.count(RegistryMetrics.EVENT.SCHEMA_REGISTRY_UNAVAILABLE);
            throw new SchemaRegistryUnavailableException(e);
          }
        });
  }

  private URL createIndexUrl(URL url) throws MalformedURLException {
    String spec = url + "/index.json";
    return new URL(spec.replaceAll("//", "/"));
  }
}
