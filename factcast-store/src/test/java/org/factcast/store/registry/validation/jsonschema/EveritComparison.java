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

import java.util.Collection;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.factcast.store.StoreConfigurationProperties.ValidationStrategy;

/**
 * Validates facts with everit and another strategy and collects all differences. Can be used by
 * several threads.
 */
@RequiredArgsConstructor
final class EveritComparison {

  private static final JsonSchemaEngine EVERIT =
      JsonSchemaEngines.forStrategy(ValidationStrategy.EVERIT);

  private static final String VALID = "valid";
  private static final String INVALID = "invalid";
  private static final String UNPARSEABLE = "unparseable";
  private static final String CRASHED = "crashed with ";

  /** everit's validator for the format uri-template, if the value is {} */
  private static final Pattern EXPECTED_CRASHES =
      Pattern.compile(CRASHED + ".*StringIndexOutOfBoundsException.*");

  private static final String NOT_LOADABLE = "schema is not loadable";

  private final ValidationStrategy candidate;
  private final AtomicInteger valid = new AtomicInteger();
  private final AtomicInteger invalid = new AtomicInteger();
  private final Queue<String> differences = new ConcurrentLinkedQueue<>();

  /** schemas that neither everit nor the candidate loads */
  private final Queue<String> notLoadable = new ConcurrentLinkedQueue<>();

  /** schemas that everit does not load, but the candidate does */
  private final Queue<String> additionallyLoadable = new ConcurrentLinkedQueue<>();

  void compare(String schemaJson, Collection<String> facts) {
    JsonSchema everit = load(EVERIT, schemaJson);
    JsonSchema other = load(JsonSchemaEngines.forStrategy(candidate), schemaJson);
    if (everit == null) {
      (other == null ? notLoadable : additionallyLoadable).add(schemaJson);
      return;
    }
    for (String fact : facts) {
      String expected = validate(everit, fact);
      if (expected.startsWith(CRASHED)) {
        assertThat(expected)
            .as("%nschema: %s%nfact: %s", schemaJson, fact)
            .matches(EXPECTED_CRASHES.asMatchPredicate());
        // publishing the fact fails nevertheless
        expected = INVALID;
      }
      String actual = other == null ? NOT_LOADABLE : validate(other, fact);
      if (!expected.equals(actual)) {
        differences.add(
            "everit: %s, %s: %s%n  schema: %s%n  fact: %s"
                .formatted(expected, candidate, actual, schemaJson, fact));
      }
      switch (expected) {
        case VALID -> valid.incrementAndGet();
        case INVALID -> invalid.incrementAndGet();
        default -> {}
      }
    }
  }

  /**
   * @param minValid number of valid facts expected, to make sure that something has been compared
   * @param minInvalid the same for invalid facts
   */
  void assertNoDifferences(int minValid, int minInvalid) {
    assertThat(differences.stream().limit(10))
        .as("%s differences, for example", differences.size())
        .isEmpty();
    assertThat(additionallyLoadable.stream().limit(10))
        .as("%s schemas are not loadable with everit, for example", additionallyLoadable.size())
        .isEmpty();
    assertThat(valid).hasValueGreaterThanOrEqualTo(minValid);
    assertThat(invalid).hasValueGreaterThanOrEqualTo(minInvalid);
  }

  void assertAllSchemasLoaded() {
    assertThat(notLoadable.stream().limit(10))
        .as("%s schemas are not loadable at all, for example", notLoadable.size())
        .isEmpty();
  }

  private static JsonSchema load(JsonSchemaEngine engine, String schemaJson) {
    try {
      return engine.compile(schemaJson);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static String validate(JsonSchema schema, String fact) {
    try {
      List<String> errors = schema.validate(fact);
      return errors.isEmpty() ? VALID : INVALID;
    } catch (JsonSchema.UnparseableJsonException e) {
      return UNPARSEABLE;
    } catch (RuntimeException | StackOverflowError e) {
      return CRASHED + e;
    }
  }
}
