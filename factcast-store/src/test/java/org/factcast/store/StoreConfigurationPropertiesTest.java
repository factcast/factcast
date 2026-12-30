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
package org.factcast.store;

import static org.assertj.core.api.Assertions.*;

import jakarta.validation.Validation;
import java.util.Map;
import org.factcast.store.StoreConfigurationProperties.ValidationStrategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class StoreConfigurationPropertiesTest {

  @Test
  void validationStrategyDefaultsToEverit() {
    assertThat(new StoreConfigurationProperties().getValidationStrategy())
        .isSameAs(ValidationStrategy.EVERIT);
  }

  @ParameterizedTest
  @CsvSource({"EVERIT,EVERIT", "SJF4J,SJF4J", "sjf4j,SJF4J"})
  void bindsValidationStrategy(String value, ValidationStrategy expected) {
    Binder binder =
        new Binder(
            new MapConfigurationPropertySource(
                Map.of("factcast.store.validation-strategy", value)));

    StoreConfigurationProperties props =
        binder.bindOrCreate("factcast.store", StoreConfigurationProperties.class);

    assertThat(props.getValidationStrategy()).isSameAs(expected);
  }

  @Test
  void safetyPollDefaultsToOneSecond() {
    assertThat(new StoreConfigurationProperties().getFactNotificationSafetyPollLatencyInMillis())
        .isEqualTo(1000);
  }

  @ParameterizedTest
  @ValueSource(longs = {500, 1000, 60_000})
  void bindsAndAcceptsSafetyPollInterval(long interval) {
    Binder binder =
        new Binder(
            new MapConfigurationPropertySource(
                Map.of(
                    "factcast.store.fact-notification-safety-poll-latency-in-millis", interval)));

    StoreConfigurationProperties props =
        binder.bindOrCreate("factcast.store", StoreConfigurationProperties.class);

    assertThat(props.getFactNotificationSafetyPollLatencyInMillis()).isEqualTo(interval);
    try (var factory = Validation.buildDefaultValidatorFactory()) {
      assertThat(
              factory
                  .getValidator()
                  .validateProperty(props, "factNotificationSafetyPollLatencyInMillis"))
          .isEmpty();
    }
  }

  @ParameterizedTest
  @ValueSource(longs = {-1, 0, 499, 60_001})
  void rejectsSafetyPollIntervalOutsideDocumentedBounds(long interval) {
    StoreConfigurationProperties props = new StoreConfigurationProperties();
    props.setFactNotificationSafetyPollLatencyInMillis(interval);

    try (var factory = Validation.buildDefaultValidatorFactory()) {
      assertThat(
              factory
                  .getValidator()
                  .validateProperty(props, "factNotificationSafetyPollLatencyInMillis"))
          .isNotEmpty();
    }
  }

  @Test
  void bindsDocumentedPublishBatchedProperties() {
    Binder binder =
        new Binder(
            new MapConfigurationPropertySource(
                Map.of(
                    "factcast.store.publish-batched.enabled", "true",
                    "factcast.store.publish-batched.max-batch-size", "1000",
                    "factcast.store.publish-batched.flush-delay-millis", "5")));

    StoreConfigurationProperties props =
        binder.bindOrCreate("factcast.store", StoreConfigurationProperties.class);

    assertThat(props.getPublishBatched().isEnabled()).isTrue();
    assertThat(props.getPublishBatched().getMaxBatchSize()).isEqualTo(1000);
    assertThat(props.getPublishBatched().getFlushDelayMillis()).isEqualTo(5);
  }

  @Test
  void publishBatchedDefaultsToDisabledWithMaxBatchSizeOf500() {
    StoreConfigurationProperties props = new StoreConfigurationProperties();

    assertThat(props.getPublishBatched().isEnabled()).isFalse();
    assertThat(props.getPublishBatched().getMaxBatchSize()).isEqualTo(500);
    assertThat(props.getPublishBatched().getFlushDelayMillis()).isZero();
  }

  @Test
  void testAfterPropertiesSet() throws Exception {
    StoreConfigurationProperties props = new StoreConfigurationProperties();
    props.setIntegrationTestMode(true);
    props.setSchemaRegistryUrl(null);
    props.setValidationEnabled(false);

    assertThatCode(props::afterPropertiesSet).doesNotThrowAnyException();

    props.setSchemaRegistryUrl("http://localhost");
    props.setValidationEnabled(false);
    assertThatCode(props::afterPropertiesSet).doesNotThrowAnyException();

    props.setValidationEnabled(true);
    assertThatCode(props::afterPropertiesSet).doesNotThrowAnyException();
  }

  @Test
  void testLogSuppressionField() {
    StoreConfigurationProperties props = new StoreConfigurationProperties();
    assertThat(props.getLogSuppression()).isNotNull();

    LogSuppressionProperties logProps = new LogSuppressionProperties();
    props.setLogSuppression(logProps);
    assertThat(props.getLogSuppression()).isSameAs(logProps);
  }
}
