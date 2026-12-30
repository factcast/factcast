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

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.SneakyThrows;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Makes sure that a JSON Schema library can be replaced or removed without touching other code. */
class JsonSchemaLibraryUsageTest {

  private static final Path SOURCES = Path.of("src/main/java");
  private static final String JSON_SCHEMA_PACKAGE =
      "org/factcast/store/registry/validation/jsonschema/";

  @ParameterizedTest
  @CsvSource({
    "everit, org\\.(everit|json)\\.",
    "sjf4j, org\\.sjf4j\\.",
  })
  void libraryIsOnlyUsedByItsEngine(String enginePackage, Pattern library) {
    assertThat(sourcesContaining(library))
        .isNotEmpty()
        .allMatch(source -> source.startsWith(JSON_SCHEMA_PACKAGE + enginePackage + "/"));
  }

  @ParameterizedTest
  @CsvSource({
    "everit, EveritJsonSchemaEngine",
    "sjf4j, Sjf4jJsonSchemaEngine",
  })
  void engineIsOnlyUsedByFactory(String enginePackage, String engine) {
    assertThat(sourcesContaining(Pattern.compile("jsonschema\\." + enginePackage + "\\.")))
        .containsExactly(JSON_SCHEMA_PACKAGE + "JsonSchemaEngines.java");
    assertThat(sourcesContaining(Pattern.compile("\\b" + engine + "\\b")))
        .containsExactlyInAnyOrder(
            JSON_SCHEMA_PACKAGE + "JsonSchemaEngines.java",
            JSON_SCHEMA_PACKAGE + enginePackage + "/" + engine + ".java");
  }

  /** ignores comments and the package declaration */
  @SneakyThrows
  private static List<String> sourcesContaining(Pattern pattern) {
    try (Stream<Path> files = Files.walk(SOURCES)) {
      return files
          .filter(p -> p.toString().endsWith(".java"))
          .filter(p -> containsCode(p, pattern))
          .map(p -> SOURCES.relativize(p).toString().replace('\\', '/'))
          .toList();
    }
  }

  @SneakyThrows
  private static boolean containsCode(Path source, Pattern pattern) {
    try (Stream<String> lines = Files.lines(source)) {
      return lines
          .map(String::trim)
          .filter(l -> !l.startsWith("*") && !l.startsWith("/") && !l.startsWith("package "))
          .anyMatch(l -> pattern.matcher(l).find());
    }
  }
}
