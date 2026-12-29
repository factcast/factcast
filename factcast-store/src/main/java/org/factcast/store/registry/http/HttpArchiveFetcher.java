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
import com.google.common.net.HttpHeaders;
import io.micrometer.core.instrument.Tags;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Optional;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.factcast.store.registry.IndexFetcher;
import org.factcast.store.registry.RegistryFileFetcher;
import org.factcast.store.registry.RegistryIndex;
import org.factcast.store.registry.SchemaRegistryUnavailableException;
import org.factcast.store.registry.metrics.RegistryMetrics;
import org.factcast.store.registry.transformation.TransformationSource;
import org.factcast.store.registry.validation.schema.SchemaSource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.retry.support.RetryTemplate;

@Slf4j
final class HttpArchiveFetcher implements IndexFetcher, RegistryFileFetcher {
  private static final int HTTP_OK = 200;
  private static final int HTTP_NOT_MODIFIED = 304;

  private final HttpUrl archiveUrl;
  private final OkHttpClient client;
  private final RegistryMetrics registryMetrics;
  private final RetryTemplate retry =
      RetryTemplate.builder()
          .retryOn(SchemaRegistryUnavailableException.class)
          .exponentialBackoff(50, 1.5, 500)
          .maxAttempts(10)
          .build();

  private String lastModified;
  private String fetchedLastModified;
  private Path archiveRoot;

  HttpArchiveFetcher(@NonNull URL baseUrl, @NonNull RegistryMetrics metrics) {
    this(baseUrl, ValidationConstants.OK_HTTP, metrics);
  }

  @VisibleForTesting
  @SuppressWarnings("java:S5803")
  HttpArchiveFetcher(
      @NonNull URL baseUrl, @NonNull OkHttpClient client, @NonNull RegistryMetrics metrics) {
    this.archiveUrl =
        HttpUrl.get(baseUrl.toString()).newBuilder().addPathSegment("registry.zip").build();
    this.client = client;
    this.registryMetrics = metrics;
  }

  void archiveApplied() {
    // Only a fully applied archive may suppress processing on a later refresh.
    lastModified = fetchedLastModified;
  }

  void endFetch() {
    discardArchive();
    fetchedLastModified = null;
  }

  @Override
  public Optional<RegistryIndex> fetchIndex() {
    fetchedLastModified = null;
    return retry.execute(context -> fetchArchive());
  }

  private Optional<RegistryIndex> fetchArchive() {
    try {
      return registryMetrics.timed(
          RegistryMetrics.OP.FETCH_REGISTRY_FILE,
          IOException.class,
          this::downloadAndValidateArchive);
    } catch (Exception e) {
      // Discard partial files before retrying and keep the last applied checkpoint.
      endFetch();
      registryMetrics.count(RegistryMetrics.EVENT.SCHEMA_REGISTRY_UNAVAILABLE);
      throw new SchemaRegistryUnavailableException(e);
    }
  }

  @Override
  public String fetchSchema(SchemaSource key) throws IOException {
    return readArchiveFile(key.id());
  }

  @Override
  public String fetchTransformation(TransformationSource key) throws IOException {
    return readArchiveFile(key.id());
  }

  private String readArchiveFile(String id) throws IOException {
    if (archiveRoot == null) {
      throw new IOException("No registry archive is loaded");
    }
    return Files.readString(resolveEntry(archiveRoot, id), StandardCharsets.UTF_8);
  }

  @SuppressWarnings("java:S5443")
  private Optional<RegistryIndex> downloadAndValidateArchive() throws IOException {
    Request.Builder request = new Request.Builder().url(archiveUrl);
    if (lastModified != null) {
      request.header(HttpHeaders.IF_MODIFIED_SINCE, lastModified);
    }
    Path root;
    String modified;
    try (Response response = client.newCall(request.build()).execute()) {
      if (response.code() == HTTP_NOT_MODIFIED && lastModified != null) {
        return Optional.empty();
      }
      if (response.code() != HTTP_OK) {
        registryMetrics.count(
            RegistryMetrics.EVENT.REGISTRY_FILE_FETCH_FAILED,
            Tags.of(RegistryMetrics.TAG_STATUS_CODE_KEY, Integer.toString(response.code())));
        throw new IOException(
            "Could not download registry.zip from "
                + archiveUrl.redact()
                + ": HTTP "
                + response.code());
      }
      root = Files.createTempDirectory("factcast-registry-");
      archiveRoot = root;
      try (InputStream stream = response.body().byteStream();
          ZipInputStream archive = new ZipInputStream(stream)) {
        ZipEntry entry;
        while ((entry = archive.getNextEntry()) != null) {
          Path target = resolveEntry(root, entry.getName());
          if (entry.isDirectory()) {
            Files.createDirectories(target);
          } else {
            Files.createDirectories(target.getParent());
            Files.copy(archive, target);
          }
          archive.closeEntry();
        }
      }
      modified = response.header(HttpHeaders.LAST_MODIFIED);
    }

    RegistryIndex index =
        RegistryIndex.fetch(new FileSystemResource(root.resolve("index.json")))
            .orElseThrow(() -> new IOException("Archive is missing index.json"));
    for (SchemaSource schema : index.schemes()) {
      requireFile(root, schema.id());
    }
    for (TransformationSource transformation : index.transformations()) {
      if (!transformation.isSynthetic()) {
        requireFile(root, transformation.id());
      }
    }
    fetchedLastModified = modified;
    return Optional.of(index);
  }

  private static void requireFile(Path root, String id) throws IOException {
    if (!Files.isRegularFile(resolveEntry(root, id))) {
      throw new IOException("Archive is missing registry file " + id);
    }
  }

  private static Path resolveEntry(Path root, String name) throws IOException {
    if (name == null || name.isBlank() || name.startsWith("/") || name.contains("\\")) {
      throw new IOException("Unsafe registry archive path: " + name);
    }
    Path target = root.resolve(name).normalize();
    if (target.equals(root) || !target.startsWith(root)) {
      throw new IOException("Unsafe registry archive path: " + name);
    }
    return target;
  }

  private void discardArchive() {
    Path root = archiveRoot;
    archiveRoot = null;
    if (root != null) {
      try (Stream<Path> files = Files.walk(root)) {
        for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
          Files.deleteIfExists(file);
        }
      } catch (IOException e) {
        log.warn("Could not remove extracted schema registry archive at {}", root, e);
      }
    }
  }
}
