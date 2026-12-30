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
package org.factcast.store.registry.validation.jsonschema;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

/**
 * Schemas and facts laid out like a schema registry source folder: {@code
 * <ns>/<type>/<version>/schema.json}, valid facts in {@code examples/*.json} and (optionally)
 * invalid facts in {@code invalid-examples/*.json}.
 *
 * <p>Defaults to the corpus in {@code src/test/resources/validation-corpus}. Set the system
 * property {@value #CORPUS_PROPERTY} to a registry source folder to use real schemas instead.
 */
final class ValidationCorpus {

  static final String CORPUS_PROPERTY = "factcast.validation.corpus";

  record Entry(String name, String schema, List<String> valid, List<String> invalid) {}

  private ValidationCorpus() {}

  static Path root() {
    String external = System.getProperty(CORPUS_PROPERTY);
    if (external != null && !external.isBlank()) {
      return Path.of(external);
    }
    try {
      return Path.of(
          Objects.requireNonNull(ValidationCorpus.class.getResource("/validation-corpus")).toURI());
    } catch (URISyntaxException e) {
      throw new IllegalStateException(e);
    }
  }

  static List<Entry> load() {
    return load(root());
  }

  static List<Entry> load(Path root) {
    try (Stream<Path> files = Files.walk(root)) {
      return files
          .filter(p -> p.getFileName().toString().equals("schema.json"))
          .sorted()
          .map(schemaFile -> entry(root, schemaFile))
          .toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Entry entry(Path root, Path schemaFile) {
    Path dir = schemaFile.getParent();
    return new Entry(
        root.relativize(dir).toString().replace('\\', '/'),
        read(schemaFile),
        readAll(dir.resolve("examples")),
        readAll(dir.resolve("invalid-examples")));
  }

  private static List<String> readAll(Path dir) {
    if (!Files.isDirectory(dir)) {
      return List.of();
    }
    try (Stream<Path> files = Files.list(dir)) {
      return files
          .filter(p -> p.toString().endsWith(".json"))
          .sorted()
          .map(ValidationCorpus::read)
          .toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String read(Path p) {
    try {
      return Files.readString(p);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
