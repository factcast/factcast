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
package org.factcast.properties;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.annotation.AnnotationAttributes;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.util.unit.DataSize;

/** Makes sure that the documented properties match the code. */
class DocumentedPropertiesTest {

  /** Exist, but are not part of any configuration metadata. */
  private static final Map<String, String> WITHOUT_METADATA =
      Map.of("vaadin.production-mode", "Vaadin does not provide metadata for it");

  /** Exist, but are not documented on purpose. */
  private static final Map<String, String> UNDOCUMENTED =
      Map.of(
          "factcast.store.offload.embedded-database-connection", "inherited, but of no use",
          "factcast.store.offload.unique-name", "inherited, but cannot be configured",
          "factcast.store.offload.xa.data-source-class-name", "inherited, but not used",
          "factcast.store.offload.xa.properties", "inherited, but not used");

  /** Have a default that depends on the environment. */
  private static final Map<String, String> DEFAULT_DESCRIBED_IN_WORDS =
      Map.of(
          "factcast.grpc.client.id", "falls back to spring.application.name",
          "factcast.snapshot.local.disk.path-to-snapshots", "value of java.io.tmpdir",
          "spring.mongodb.database", "the default is defined by the snapshot cache");

  private static final Path ROOT = projectRoot();

  private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{(?<name>[\\w.-]+)");

  private static PropertyMetadata metadata;
  private static List<PropertyDocs.Entry> docs;

  @BeforeAll
  static void load() throws IOException {
    metadata = PropertyMetadata.load();
    docs = PropertyDocs.read(ROOT.resolve("factcast-docs/src/main/asciidoc/modules/ROOT/pages"));
  }

  @Test
  void documentedPropertiesExist() {
    assertThat(docs)
        .isNotEmpty()
        .allSatisfy(
            doc -> {
              assertThat(isKebabCase(doc.name())).as("%s is in kebab-case", doc).isTrue();
              assertThat(exists(doc.name())).as("%s exists in the code", doc).isTrue();
            });
  }

  @Test
  void existingPropertiesAreDocumented() {
    Set<String> documented =
        docs.stream()
            .filter(doc -> doc.page().equals(PropertyDocs.REFERENCE_PAGE))
            .map(doc -> doc.name().replaceAll("\\.<.*", ""))
            .collect(Collectors.toSet());

    List<String> missing = new ArrayList<>(metadata.names("factcast."));
    assertThat(missing).isNotEmpty();
    missing.removeAll(documented);
    missing.removeAll(UNDOCUMENTED.keySet());

    assertThat(missing).as("properties missing in %s", PropertyDocs.REFERENCE_PAGE).isEmpty();
  }

  @Test
  void documentedDefaultsMatch() {
    assertThat(docs)
        .filteredOn(doc -> doc.defaultValue() != null)
        .filteredOn(doc -> !WITHOUT_METADATA.containsKey(doc.name()))
        .filteredOn(doc -> !DEFAULT_DESCRIBED_IN_WORDS.containsKey(doc.name()))
        .isNotEmpty()
        .allSatisfy(
            doc -> {
              Object actual = metadata.defaultValue(doc.name());
              assertThat(isSameValue(doc.defaultValue(), actual))
                  .as("%s has the default '%s', not '%s'", doc, actual, doc.defaultValue())
                  .isTrue();
            });
  }

  /** The names are used as they are, so that only kebab-case resolves all notations. */
  @Test
  void placeholdersReferToExistingProperties() throws IOException {
    List<String> placeholders = new ArrayList<>();
    for (Path file : mainSources()) {
      Matcher matcher = PLACEHOLDER.matcher(Files.readString(file));
      while (matcher.find()) {
        placeholders.add(matcher.group("name"));
      }
    }
    assertLookupsAreValid(placeholders);
  }

  @Test
  void conditionsReferToExistingProperties() throws IOException {
    List<String> names = new ArrayList<>();
    CachingMetadataReaderFactory factory = new CachingMetadataReaderFactory();
    for (Resource type :
        new PathMatchingResourcePatternResolver()
            .getResources("classpath*:org/factcast/**/*.class")) {
      MetadataReader reader = factory.getMetadataReader(type);
      names.addAll(conditionalProperties(reader.getAnnotationMetadata()));
      reader
          .getAnnotationMetadata()
          .getAnnotatedMethods(ConditionalOnProperty.class.getName())
          .forEach(method -> names.addAll(conditionalProperties(method)));
    }
    assertLookupsAreValid(names);
  }

  /** Otherwise, the properties of a module would silently be ignored by the other tests. */
  @Test
  void allConfigurationTypesHaveMetadata() throws IOException {
    List<String> types =
        mainSources().stream()
            .filter(file -> contains(file, "@ConfigurationProperties("))
            .map(DocumentedPropertiesTest::typeName)
            .toList();

    assertThat(types)
        .isNotEmpty()
        .allSatisfy(
            type ->
                assertThat(metadata.configurationTypes())
                    .as(
                        "%s has metadata (needs spring-boot-configuration-processor in its module,"
                            + " and the module as a dependency of this one)",
                        type)
                    .contains(type));
  }

  @Test
  void exceptionsAreStillNeeded() {
    Set<String> documented =
        docs.stream().map(PropertyDocs.Entry::name).collect(Collectors.toSet());

    assertThat(documented).containsAll(WITHOUT_METADATA.keySet());
    assertThat(documented).containsAll(DEFAULT_DESCRIBED_IN_WORDS.keySet());
    assertThat(documented).doesNotContainAnyElementsOf(UNDOCUMENTED.keySet());
    assertThat(metadata.names("factcast.")).containsAll(UNDOCUMENTED.keySet());
    assertThat(WITHOUT_METADATA.keySet()).noneMatch(metadata::exists);
  }

  private static void assertLookupsAreValid(List<String> names) {
    assertThat(names)
        .isNotEmpty()
        .allSatisfy(
            name -> {
              assertThat(isKebabCase(name)).as("%s is in kebab-case", name).isTrue();
              assertThat(metadata.isDeclared(name)).as("%s is declared", name).isTrue();
            });
  }

  private static boolean exists(String name) {
    return WITHOUT_METADATA.containsKey(name) || metadata.exists(name);
  }

  private static boolean isKebabCase(String name) {
    return name.replaceAll("\\.<.*", "").matches("[a-z][a-z0-9-]*(\\.[a-z][a-z0-9-]*)*");
  }

  /** Accepts explanations in parentheses, like "15000 (15sec)". */
  private static boolean isSameValue(String documented, Object actual) {
    String text = documented.replaceAll("\\s+\\([^)]*\\)$", "").replace("`", "");
    if (Set.of("", "none", "---").contains(text)) {
      return actual == null;
    }
    try {
      if (actual instanceof Duration duration) {
        return DurationStyle.detectAndParse(text, ChronoUnit.SECONDS).equals(duration);
      }
      if (actual instanceof DataSize size) {
        return DataSize.parse(text).equals(size);
      }
    } catch (IllegalArgumentException e) {
      return false;
    }
    return text.equals(String.valueOf(actual));
  }

  private static List<String> conditionalProperties(AnnotatedTypeMetadata annotated) {
    List<String> names = new ArrayList<>();
    for (AnnotationAttributes condition :
        annotated.getMergedRepeatableAnnotationAttributes(
            ConditionalOnProperty.class, ConditionalOnProperties.class, false)) {
      String prefix = condition.getString("prefix");
      Stream.of("value", "name")
          .flatMap(attribute -> Arrays.stream(condition.getStringArray(attribute)))
          .map(name -> prefix.isEmpty() ? name : prefix + "." + name)
          .forEach(names::add);
    }
    return names;
  }

  /** The Java sources of all published modules that are Spring based. */
  private static List<Path> mainSources() throws IOException {
    List<Path> sources = new ArrayList<>();
    try (Stream<Path> modules = Files.list(ROOT)) {
      for (Path module :
          modules
              .filter(m -> m.getFileName().toString().startsWith("factcast-"))
              // placeholders of Maven rather than Spring
              .filter(m -> !m.getFileName().toString().startsWith("factcast-schema-registry"))
              .map(m -> m.resolve("src/main/java"))
              .filter(Files::isDirectory)
              .toList()) {
        try (Stream<Path> files = Files.walk(module)) {
          files.filter(f -> f.toString().endsWith(".java")).forEach(sources::add);
        }
      }
    }
    return sources;
  }

  private static boolean contains(Path file, String text) {
    try {
      return Files.readString(file).contains(text);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String typeName(Path source) {
    String path = source.toString().replace('\\', '/');
    return path.substring(
            path.indexOf("/src/main/java/") + "/src/main/java/".length(), path.length() - 5)
        .replace('/', '.');
  }

  private static Path projectRoot() {
    Path path = Path.of("").toAbsolutePath();
    while (!Files.isDirectory(path.resolve("factcast-docs"))) {
      path = Objects.requireNonNull(path.getParent(), "project root not found");
    }
    return path;
  }
}
