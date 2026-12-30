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
package org.factcast.store.registry.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import io.micrometer.core.instrument.Tags;
import java.util.*;
import lombok.SneakyThrows;
import org.factcast.core.Fact;
import org.factcast.store.StoreConfigurationProperties;
import org.factcast.store.StoreConfigurationProperties.ValidationStrategy;
import org.factcast.store.registry.NOPRegistryMetrics;
import org.factcast.store.registry.SchemaRegistry;
import org.factcast.store.registry.metrics.RegistryMetrics;
import org.factcast.store.registry.metrics.RegistryMetrics.EVENT;
import org.factcast.store.registry.validation.jsonschema.JsonSchema;
import org.factcast.store.registry.validation.jsonschema.JsonSchemaEngines;
import org.factcast.store.registry.validation.schema.SchemaKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

public class FactValidatorTest {
  @Test
  void testSchemaRegistryDisabled() throws Exception {

    StoreConfigurationProperties props = mock(StoreConfigurationProperties.class);
    when(props.isSchemaRegistryConfigured()).thenReturn(false);

    FactValidator uut =
        new FactValidator(props, mock(SchemaRegistry.class), mock(RegistryMetrics.class));
    Fact probeFact = Fact.builder().ns("foo").type("bar").version(1).buildWithoutPayload();
    assertThat(uut.validate(probeFact)).isEmpty();
  }

  @Test
  void testValidationDisabled() throws Exception {

    StoreConfigurationProperties props = mock(StoreConfigurationProperties.class);
    when(props.isSchemaRegistryConfigured()).thenReturn(true);
    when(props.isValidationEnabled()).thenReturn(false);

    FactValidator uut =
        new FactValidator(props, mock(SchemaRegistry.class), mock(RegistryMetrics.class));
    Fact probeFact = Fact.builder().ns("foo").type("bar").version(1).buildWithoutPayload();
    assertThat(uut.validate(probeFact)).isEmpty();
  }

  @Test
  void testFailsToValidateIfNotValidatable() {
    var registryMetrics = spy(new NOPRegistryMetrics());

    StoreConfigurationProperties props = mock(StoreConfigurationProperties.class);
    when(props.isSchemaRegistryConfigured()).thenReturn(true);
    when(props.isValidationEnabled()).thenReturn(true);
    when(props.isAllowUnvalidatedPublish()).thenReturn(false);

    FactValidator uut = new FactValidator(props, mock(SchemaRegistry.class), registryMetrics);
    Fact probeFact = Fact.builder().ns("foo").type("bar").buildWithoutPayload();
    assertThat(uut.validate(probeFact)).isNotEmpty();

    verify(registryMetrics).count(eq(EVENT.FACT_VALIDATION_FAILED), any(Tags.class));
  }

  @Test
  void testValidateIfNotValidatableButAllowed() throws Exception {

    StoreConfigurationProperties props = mock(StoreConfigurationProperties.class);
    when(props.isSchemaRegistryConfigured()).thenReturn(true);
    when(props.isValidationEnabled()).thenReturn(true);
    when(props.isAllowUnvalidatedPublish()).thenReturn(true);

    FactValidator uut =
        new FactValidator(props, mock(SchemaRegistry.class), mock(RegistryMetrics.class));
    Fact probeFact = Fact.builder().ns("foo").type("bar").buildWithoutPayload();
    assertThat(uut.validate(probeFact)).isEmpty();
  }

  @Test
  void testValidateIfNotValidatableAndDisallowed() throws Exception {

    StoreConfigurationProperties props = mock(StoreConfigurationProperties.class);
    when(props.isSchemaRegistryConfigured()).thenReturn(true);
    when(props.isValidationEnabled()).thenReturn(true);
    when(props.isAllowUnvalidatedPublish()).thenReturn(false);

    FactValidator uut =
        new FactValidator(props, mock(SchemaRegistry.class), mock(RegistryMetrics.class));
    Fact probeFact = Fact.builder().ns("foo").type("bar").buildWithoutPayload();
    assertThat(uut.validate(probeFact))
        .hasSize(1)
        .first()
        .extracting(FactValidationError::message)
        .matches(s -> s.contains("Fact is not validatable"));
  }

  @Test
  void testFailsToValidateIfValidatableButMissingSchema() throws Exception {
    var registryMetrics = spy(new NOPRegistryMetrics());

    StoreConfigurationProperties props = mock(StoreConfigurationProperties.class);
    when(props.isSchemaRegistryConfigured()).thenReturn(true);
    when(props.isValidationEnabled()).thenReturn(true);
    when(props.isAllowUnvalidatedPublish()).thenReturn(false);
    SchemaRegistry sr = mock(SchemaRegistry.class);
    when(sr.get(Mockito.any(SchemaKey.class))).thenReturn(Optional.empty());

    FactValidator uut = new FactValidator(props, sr, registryMetrics);
    Fact probeFact = Fact.builder().ns("foo").type("bar").version(8).buildWithoutPayload();
    assertThat(uut.validate(probeFact)).isNotEmpty();

    verify(registryMetrics).count(eq(EVENT.SCHEMA_MISSING), any(Tags.class));
  }

  @Test
  void testValidateWithMatchingSchema() throws Exception {

    StoreConfigurationProperties props = mock(StoreConfigurationProperties.class);
    when(props.isSchemaRegistryConfigured()).thenReturn(true);
    when(props.isValidationEnabled()).thenReturn(true);
    when(props.isAllowUnvalidatedPublish()).thenReturn(false);

    SchemaRegistry sr = mock(SchemaRegistry.class);
    String schemaJson =
        """

        {
          "additionalProperties" : false,
          "properties" : {
            "firstName" : {
              "type": "string"
            }
          },
          "required": ["firstName"]
        }\
        """;

    JsonSchema schema = schema(schemaJson);
    when(sr.get(Mockito.any(SchemaKey.class))).thenReturn(Optional.of(schema));

    FactValidator uut = new FactValidator(props, sr, mock(RegistryMetrics.class));
    Fact probeFact =
        Fact.builder().ns("foo").type("bar").version(1).build("{\"firstName\":\"Peter\"}");
    assertThat(uut.validate(probeFact)).isEmpty();
  }

  @Test
  void testValidateWithoutMatchingSchema() throws Exception {

    StoreConfigurationProperties props = mock(StoreConfigurationProperties.class);
    when(props.isSchemaRegistryConfigured()).thenReturn(true);
    when(props.isValidationEnabled()).thenReturn(true);
    when(props.isAllowUnvalidatedPublish()).thenReturn(true);

    SchemaRegistry sr = mock(SchemaRegistry.class);
    when(sr.get(Mockito.any(SchemaKey.class))).thenReturn(Optional.empty());

    FactValidator uut = new FactValidator(props, sr, mock(RegistryMetrics.class));
    Fact probeFact =
        Fact.builder().ns("foo").type("bar").version(1).build("{\"firstName\":\"Peter\"}");
    assertThat(uut.validate(probeFact)).isEmpty();
  }

  @Test
  void testFailsToValidateWithMatchingSchemaButNonMatchingFact() throws Exception {
    var registryMetrics = spy(new NOPRegistryMetrics());

    StoreConfigurationProperties props = mock(StoreConfigurationProperties.class);
    when(props.isSchemaRegistryConfigured()).thenReturn(true);
    when(props.isValidationEnabled()).thenReturn(true);
    when(props.isAllowUnvalidatedPublish()).thenReturn(false);

    SchemaRegistry sr = mock(SchemaRegistry.class);
    String schemaJson =
        """

        {
          "additionalProperties" : false,
          "properties" : {
            "firstName" : {
              "type": "string"
            }
          },
          "required": ["firstName"]
        }\
        """;

    JsonSchema schema = schema(schemaJson);
    when(sr.get(Mockito.any(SchemaKey.class))).thenReturn(Optional.of(schema));

    FactValidator uut = new FactValidator(props, sr, registryMetrics);
    Fact probeFact = Fact.builder().ns("foo").type("bar").version(1).build("{}");
    assertThat(uut.validate(probeFact)).isNotEmpty();

    verify(registryMetrics).count(eq(EVENT.FACT_VALIDATION_FAILED), any(Tags.class));
  }

  @Test
  void testIsValidateable() throws Exception {
    Fact validFact = Fact.builder().ns("ns").type("type").version(1).buildWithoutPayload();
    assertThat(FactValidator.isValidateable(validFact)).isTrue();
  }

  @Test
  void testIsValidateableWithoutType() throws Exception {
    Fact invalidFact = Fact.builder().ns("ns").version(1).buildWithoutPayload();
    assertThat(FactValidator.isValidateable(invalidFact)).isFalse();
  }

  @Test
  void testIsValidateableWithoutVersion() throws Exception {
    Fact invalidFact = Fact.builder().ns("ns").type("type").buildWithoutPayload();
    assertThat(FactValidator.isValidateable(invalidFact)).isFalse();
  }

  @SneakyThrows
  @Test
  void testTryValidateWithoutError() {
    SchemaRegistry registry = mock(SchemaRegistry.class);
    FactValidator uut =
        new FactValidator(
            mock(StoreConfigurationProperties.class), registry, mock(RegistryMetrics.class));

    assertThat(uut.tryValidate(mock(SchemaKey.class), schema("{}"), "{}")).isEmpty();
  }

  @Test
  void testMissingSchema() {
    SchemaRegistry registry = mock(SchemaRegistry.class);
    Fact f = Fact.builder().ns("ns").type("type").version(1).buildWithoutPayload();
    FactValidator uut =
        new FactValidator(
            mock(StoreConfigurationProperties.class), registry, mock(RegistryMetrics.class));

    assertThat(uut.doValidate(f))
        .first()
        .extracting(FactValidationError::message)
        .matches(
            s -> s.contains("The schema for SchemaKey(ns=ns, type=type, version=1) is missing"));
  }

  @ParameterizedTest
  @EnumSource
  void testBrokenJson(ValidationStrategy strategy) {
    SchemaRegistry registry = mock(SchemaRegistry.class);
    Fact f = spy(Fact.builder().ns("ns").type("type").version(1).build("is b0rken}"));
    when(registry.get(SchemaKey.from(f)))
        .thenReturn(Optional.of(JsonSchemaEngines.forStrategy(strategy).compile("{}")));
    FactValidator uut =
        new FactValidator(
            mock(StoreConfigurationProperties.class), registry, mock(RegistryMetrics.class));

    assertThat(uut.doValidate(f))
        .first()
        .extracting(FactValidationError::message)
        .matches(s -> s.contains("Fact is not parseable"));
  }

  /** The JSON parser of everit finds this mistake only when validating the elements. */
  @ParameterizedTest
  @EnumSource
  void testBrokenArray(ValidationStrategy strategy) {
    SchemaRegistry registry = mock(SchemaRegistry.class);
    Fact f = spy(Fact.builder().ns("ns").type("type").version(1).build("{\"a\": [1,,2]}"));
    when(registry.get(SchemaKey.from(f)))
        .thenReturn(
            Optional.of(
                JsonSchemaEngines.forStrategy(strategy)
                    .compile("{\"properties\": {\"a\": {\"items\": {\"type\": \"integer\"}}}}")));
    FactValidator uut =
        new FactValidator(
            mock(StoreConfigurationProperties.class), registry, mock(RegistryMetrics.class));

    assertThat(uut.doValidate(f))
        .first()
        .extracting(FactValidationError::message)
        .matches(s -> s.contains("Fact is not parseable"));
  }

  @SneakyThrows
  @ParameterizedTest
  @EnumSource
  void testTryValidateWithError(ValidationStrategy strategy) {
    SchemaRegistry registry = mock(SchemaRegistry.class);
    FactValidator uut =
        new FactValidator(
            mock(StoreConfigurationProperties.class), registry, mock(RegistryMetrics.class));

    List<FactValidationError> errors =
        uut.tryValidate(
            mock(SchemaKey.class),
            JsonSchemaEngines.forStrategy(strategy)
                .compile(
                    """
                {
                    "properties": {
                        "bubabi": {
                            "description": "A unique identifier",
                            "type": "string"
                        }
                    },
                    "required": [
                        "bubabi" \s
                    ]
                }\
                """),
            "{}");
    assertThat(errors)
        .hasSize(1)
        .first()
        .extracting(FactValidationError::message)
        .matches(s -> s.contains("required") && s.contains("bubabi"));
  }

  private static JsonSchema schema(String json) {
    return JsonSchemaEngines.forStrategy(ValidationStrategy.EVERIT).compile(json);
  }
}
