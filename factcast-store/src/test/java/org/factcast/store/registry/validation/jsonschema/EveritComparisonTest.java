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

import static java.util.stream.Collectors.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.google.common.io.Resources;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URL;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import lombok.SneakyThrows;
import org.factcast.store.StoreConfigurationProperties.ValidationStrategy;
import org.factcast.test.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Ensures that every {@link ValidationStrategy} accepts and rejects the same facts as everit,
 * whether or not everit is right.
 *
 * <p>This is not a unit test only because it takes a while.
 *
 * <p>Before switching the strategy, you can check the schemas and examples of your own registry:
 *
 * <pre>
 * ./mvnw -pl factcast-store verify -DskipUnitTests -Dit.test=EveritComparisonTest \
 *   -Dfactcast.validation.corpus=/path/to/registry-source
 * </pre>
 *
 * With {@code -Dfactcast.validation.generated-schemas=3000}, more than the default number of
 * generated schemas are used.
 */
@IntegrationTest
class EveritComparisonTest {

  static {
    // Before JDK 22, every response of the HttpServer would be delayed by 40 ms (JDK-6968351).
    System.setProperty("sun.net.httpserver.nodelay", "true");
  }

  private static final int GENERATED_SCHEMAS =
      Integer.getInteger("factcast.validation.generated-schemas", 50);

  private static final List<OfficialTestSuite.Case> SUITE = OfficialTestSuite.load();

  private static final Map<String, List<String>> SUITE_FACTS_BY_SCHEMA =
      SUITE.stream()
          .collect(
              groupingBy(
                  OfficialTestSuite.Case::schema,
                  mapping(OfficialTestSuite.Case::fact, toUnmodifiableList())));

  static Stream<ValidationStrategy> candidates() {
    return Stream.of(ValidationStrategy.values()).filter(s -> s != ValidationStrategy.EVERIT);
  }

  @ParameterizedTest
  @MethodSource("candidates")
  void officialTestSuite(ValidationStrategy candidate) {
    EveritComparison comparison = new EveritComparison(candidate);

    SUITE_FACTS_BY_SCHEMA.entrySet().parallelStream()
        .forEach(e -> comparison.compare(e.getKey(), e.getValue()));

    comparison.assertNoDifferences(1000, 500);
    comparison.assertAllSchemasLoaded();
  }

  /** everit is not perfect, but if there were many failures, we would not test what we want to */
  @Test
  void officialTestSuiteIsUsedCorrectly() {
    JsonSchemaEngine everit = JsonSchemaEngines.forStrategy(ValidationStrategy.EVERIT);
    long asExpected =
        SUITE.stream()
            .filter(
                c -> {
                  try {
                    return everit.compile(c.schema()).validate(c.fact()).isEmpty() == c.valid();
                  } catch (RuntimeException e) {
                    return false;
                  }
                })
            .count();

    assertThat((double) asExpected / SUITE.size()).isGreaterThan(0.97);
  }

  @ParameterizedTest
  @MethodSource("candidates")
  void everySchemaOfOfficialTestSuiteWithEveryFact(ValidationStrategy candidate) {
    EveritComparison comparison = new EveritComparison(candidate);
    Set<String> facts =
        Stream.concat(
                SUITE.stream().map(OfficialTestSuite.Case::fact),
                JsonMutations.VALUES.stream().map(OfficialTestSuite::wrapValue))
            .collect(toSet());

    SUITE_FACTS_BY_SCHEMA.keySet().parallelStream()
        .forEach(schema -> comparison.compare(schema, facts));

    comparison.assertNoDifferences(100_000, 50_000);
  }

  @ParameterizedTest
  @MethodSource("candidates")
  void corpus(ValidationStrategy candidate) {
    EveritComparison comparison = new EveritComparison(candidate);

    ValidationCorpus.load().parallelStream()
        .forEach(
            entry -> {
              comparison.compare(entry.schema(), entry.valid());
              comparison.compare(entry.schema(), entry.invalid());
              entry
                  .valid()
                  .forEach(fact -> comparison.compare(entry.schema(), JsonMutations.of(fact)));
            });

    comparison.assertNoDifferences(1, 1);
    comparison.assertAllSchemasLoaded();
  }

  @ParameterizedTest
  @MethodSource("candidates")
  void generatedSchemas(ValidationStrategy candidate) {
    EveritComparison comparison = new EveritComparison(candidate);

    SchemaGenerator.generate(GENERATED_SCHEMAS).parallelStream()
        .forEach(
            generated -> {
              comparison.compare(generated.schema(), generated.validFacts());
              comparison.compare(
                  generated.schema(), JsonMutations.of(generated.validFacts().get(0)));
            });

    comparison.assertNoDifferences(GENERATED_SCHEMAS, GENERATED_SCHEMAS);
    comparison.assertAllSchemasLoaded();
  }

  /**
   * Within arrays and objects, everit compares values differently: 1 and 1.0 are not the same, and
   * null might be the same as a missing key.
   */
  @ParameterizedTest
  @MethodSource("candidates")
  void literals(ValidationStrategy candidate) {
    EveritComparison comparison = new EveritComparison(candidate);
    List<String> scalars =
        List.of("null", "true", "0", "1", "1.0", "1.5", "9223372036854775808", "\"x\"", "\"\"");
    Set<String> values = new HashSet<>(scalars);
    values.addAll(List.of("[]", "{}", "[1, 1]", "[1, 1.0]", "[1, null]"));
    for (String a : scalars) {
      for (String pattern :
          List.of("[%s]", "[[%s]]", "[{\"a\": %s}]", "{\"a\": %s}", "{\"b\": %s}")) {
        values.add(pattern.formatted(a));
      }
      values.add("{\"a\": {\"a\": %s}, \"b\": [%s]}".formatted(a, a));
      for (String b : List.of("null", "1", "1.0")) {
        values.add("{\"a\": %s, \"b\": %s}".formatted(a, b));
        values.add("{\"a\": %s, \"c\": %s}".formatted(a, b));
      }
    }
    Set<String> facts = values.stream().map(OfficialTestSuite::wrapValue).collect(toSet());

    for (String draft : List.of("draft-04", "draft-07")) {
      for (String value : values) {
        for (String keywords :
            List.of(
                "\"const\": %s",
                "\"enum\": [%s]",
                "\"enum\": [\"y\", %s, 1, {\"b\": 1, \"c\": null}]",
                "\"enum\": [[1], %s], \"const\": {\"a\": 1}, \"allOf\": [{\"minProperties\": 1}]",
                "\"not\": {\"const\": %s}, \"maxProperties\": 1, \"anyOf\": [{\"minItems\": 1}]")) {
          comparison.compare(
              """
              {"$schema": "http://json-schema.org/%s/schema#", "properties": {"value": {%s}}}
              """
                  .formatted(draft, keywords.formatted(value)),
              facts);
        }
      }
    }

    comparison.assertNoDifferences(10_000, 10_000);
    comparison.assertAllSchemasLoaded();
  }

  /**
   * everit does not validate the schema itself, so there might be schemas with mistakes that went
   * unnoticed. They still have to work, unless everit does not load them either.
   */
  @ParameterizedTest
  @MethodSource("candidates")
  void malformedSchemas(ValidationStrategy candidate) {
    EveritComparison comparison = new EveritComparison(candidate);
    // the only known differences, not worth the effort: everit makes a difference between 0.0 and
    // -0.0, and crashes for some facts if an enum contains a number beyond the range of a double
    List<String> values =
        JsonMutations.VALUES.stream().filter(v -> !Set.of("-0.0", "1e400").contains(v)).toList();

    factsBySchema().entrySet().parallelStream()
        .forEach(
            e ->
                JsonMutations.of(e.getKey(), values)
                    .forEach(schema -> comparison.compare(schema, e.getValue())));

    comparison.assertNoDifferences(10_000, 5_000);
  }

  @ParameterizedTest
  @MethodSource("candidates")
  void identifiers(ValidationStrategy candidate) {
    EveritComparison comparison = new EveritComparison(candidate);
    List<String> ids =
        List.of(
            "",
            "#",
            "#foo",
            "#/definitions/foo",
            "foo",
            "/properties/foo",
            "foo.json#bar",
            "http://localhost:1/foo.json",
            "http://localhost:1/foo.json#/definitions/foo",
            "urn:foo:bar",
            "not a URI",
            "http://[");

    factsBySchema().entrySet().parallelStream()
        .filter(e -> e.getKey().contains("$ref"))
        .forEach(
            e ->
                Stream.of("id", "$id")
                    .flatMap(name -> JsonMutations.withProperty(e.getKey(), name, ids).stream())
                    .forEach(schema -> comparison.compare(schema, e.getValue())));

    comparison.assertNoDifferences(1_000, 500);
  }

  private static Map<String, List<String>> factsBySchema() {
    Map<String, List<String>> result = new HashMap<>(SUITE_FACTS_BY_SCHEMA);
    // those would be downloaded over and over again
    result.keySet().removeIf(schema -> schema.contains("\"$ref\":\"http"));
    SchemaGenerator.Generated generated = SchemaGenerator.forSeed(4);
    result.put(generated.schema(), generated.validFacts());
    return result;
  }

  @ParameterizedTest
  @MethodSource("candidates")
  @SneakyThrows
  void referencesToOtherDocuments(ValidationStrategy candidate) {
    HttpServer server =
        HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/",
        exchange -> {
          String path = exchange.getRequestURI().getPath();
          URL document = getClass().getResource("/validation-references" + path);
          if (path.startsWith("/redirect")) {
            exchange
                .getResponseHeaders()
                .add(
                    "Location",
                    "http://" + exchange.getRequestHeaders().getFirst("Host") + "/plain.json");
            exchange.sendResponseHeaders(302, -1);
          } else {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            byte[] body = document == null ? new byte[0] : Resources.toByteArray(document);
            exchange.sendResponseHeaders(document == null ? 404 : 200, body.length);
            exchange.getResponseBody().write(body);
          }
          exchange.close();
        });
    server.start();
    try {
      String base = "http://localhost:" + server.getAddress().getPort();
      Set<String> facts =
          Stream.concat(
                  JsonMutations.VALUES.stream(),
                  Stream.of(
                      "2",
                      "3",
                      "4",
                      "\"abcd\"",
                      "[1, \"abc\", \"a\", 1]",
                      "[1, \"abc\", \"b\"]",
                      "[\"a\"]",
                      "[1, \"abcd\"]",
                      "\"//localhost/path\"",
                      "{\"a\": \"tomorrow\"}",
                      "{\"a\": \"2026-09-16\"}",
                      "{\"b\": \"relative/path\"}",
                      "{\"b\": \"//localhost/path\"}",
                      "{\"b\": \"http://localhost/path\"}",
                      "{\"a\": {\"a\": null}}",
                      "{\"a\": {\"a\": 1.5}}",
                      "{\"a\": {\"a\": {\"a\": 7}}}"))
              .map(OfficialTestSuite::wrapValue)
              .collect(toSet());
      EveritComparison comparison = new EveritComparison(candidate);

      for (String metaSchema : List.of("draft-04", "draft-06", "draft-07", "unknown")) {
        for (String ref :
            List.of(
                "/plain.json",
                "/plain.json#",
                "/plain.json#/definitions/tuple",
                "/plain.json#/definitions/tuple/items/0",
                "/plain.json#/definitions/tuple/additionalItems",
                "/plain.json#/container/text",
                "/plain.json#/container",
                "/plain.json#/missing",
                "/sub/relative.json#/definitions/back",
                "/draft4.json",
                "/draft4.json#anchor",
                "/draft4.json#/definitions/a",
                "/draft4.json#/definitions/b",
                "/draft4.json#/definitions/c",
                "/formats.json",
                "/formats.json#/definitions/a",
                "/draft4-formats.json",
                "/draft4-formats.json#/definitions/a",
                "/draft4-formats.json#/definitions/b",
                "/draft7-formats.json",
                "/draft7-formats.json#/definitions/a",
                "/draft7-formats.json#/definitions/b",
                "/recursive.json",
                "/recursive.json#/properties/a",
                "/redirect",
                "/redirect#/definitions/text",
                "/malformed.json",
                "/malformed.json#/definitions/ok",
                "/array.json",
                "/boolean.json",
                "/broken.json",
                "/missing.json")) {
          comparison.compare(
              """
              {"$schema": "http://json-schema.org/%s/schema#",
               "properties": {"value": {"$ref": "%s"}}}
              """
                  .formatted(metaSchema, base + ref),
              facts);
          comparison.compare(
              """
              {"$schema": "http://json-schema.org/%s/schema#", "%s": "%s",
               "properties": {"value": {"$ref": "%s"}}}
              """
                  .formatted(
                      metaSchema,
                      metaSchema.equals("draft-04") ? "id" : "$id",
                      base + "/some/schema.json",
                      ".." + ref),
              facts);
        }
      }

      comparison.assertNoDifferences(1_000, 1_000);
    } finally {
      server.stop(0);
    }
  }

  @ParameterizedTest
  @MethodSource("candidates")
  @SneakyThrows
  void concurrentValidation(ValidationStrategy candidate) {
    record Expectation(JsonSchema schema, String fact, boolean valid) {}
    List<Expectation> expectations = new ArrayList<>();
    for (SchemaGenerator.Generated generated : SchemaGenerator.generate(5)) {
      JsonSchema everit =
          JsonSchemaEngines.forStrategy(ValidationStrategy.EVERIT).compile(generated.schema());
      JsonSchema schema = JsonSchemaEngines.forStrategy(candidate).compile(generated.schema());
      List<String> mutations =
          JsonMutations.of(generated.validFacts().get(0), List.of("1", "\"x\"", "null"));
      for (String fact : mutations) {
        expectations.add(new Expectation(schema, fact, everit.validate(fact).isEmpty()));
      }
    }

    ExecutorService threads = Executors.newFixedThreadPool(8);
    try {
      List<Future<Long>> wrongResults = new ArrayList<>();
      for (int i = 0; i < 8; i++) {
        List<Expectation> shuffled = new ArrayList<>(expectations);
        Collections.shuffle(shuffled, new Random(i));
        wrongResults.add(
            threads.submit(
                () ->
                    shuffled.stream()
                        .filter(e -> e.schema().validate(e.fact()).isEmpty() != e.valid())
                        .count()));
      }
      for (Future<Long> wrong : wrongResults) {
        assertThat(wrong.get()).isZero();
      }
    } finally {
      threads.shutdownNow();
    }
  }
}
