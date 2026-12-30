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

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import java.util.*;
import lombok.*;
import lombok.experimental.Accessors;
import lombok.extern.slf4j.Slf4j;
import org.factcast.store.internal.pipeline.AutoFlushingServerPipeline;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.validation.annotation.Validated;

@ConfigurationProperties(prefix = StoreConfigurationProperties.PROPERTIES_PREFIX)
@Data
@Slf4j
@Accessors(fluent = false)
@Validated
public class StoreConfigurationProperties implements InitializingBean {

  public static final String PROPERTIES_PREFIX = "factcast.store";

  /** defines the fetchSize of a database query */
  @Positive int pageSize = 50;

  /**
   * Recent serial range to probe backwards before searching all matching facts for state queries.
   * This counts serial positions, not rows or milliseconds. Set to zero to disable the probe.
   */
  @Min(1)
  int stateQueryBackwardScanWindow = 20000;

  /** defines the max number of Facts being scheduled for transformation */
  @Positive
  @Max(5000)
  @Min(10)
  int transformationCachePageSize = 100;

  /**
   * defines the max number of transformed Facts being buffered in order to make flushing more
   * efficient. This cannot be equal or greater than 10000, due to JDBC restrictions. Be careful
   * when setting this to a high value, as this could cause memory issues in combination with large
   * Facts.
   */
  @Positive
  @Max(9999)
  int transformationCacheBufferSize = 50;

  /**
   * Optional URL to a Schema Registry. If this is null, validation will be disabled and a warning
   * will be issued. (Defaults to null) Currently a String type due to the fact that "classpath:" is
   * a spring-only protocol
   */
  String schemaRegistryUrl;

  /**
   * Load an HTTP schema registry from registry.zip during startup, falling back to individual
   * files.
   */
  boolean schemaRegistryZipEnabled;

  /**
   * If a schemaRegistryUrl is set, you can still decide to enable or disable validation based on
   * the definitions there. This is mostly useful for batch insertions during a bigger migration for
   * example where your facts are already validated, and you want to reduce load on the FactCast
   * server.
   */
  boolean validationEnabled = true;

  public enum ValidationStrategy {
    EVERIT,
    SJF4J
  }

  /**
   * If validation is enabled, this selects the library used to validate facts against their schema.
   * Apart from rare cases (see the documentation), all strategies accept and reject the same facts,
   * but differ in performance and in the texts of the error messages.
   */
  @NotNull ValidationStrategy validationStrategy = ValidationStrategy.EVERIT;

  /**
   * If validation is enabled, this controls if the local snapshot of the registry is persisted to
   * psql or just kept in mem. (Defaults to true)
   */
  boolean persistentRegistry = true;

  /**
   * If validation is enabled, this controls if transformed facts are persistently cached in
   * postgres, rather than in memory. (Defaults to false)
   */
  boolean persistentTransformationCache;

  /**
   * when using the inmem impl of the transformation cache, this is the max number of entries
   * cached.
   */
  @Positive
  @Min(100)
  int inMemTransformationCacheCapacity = 100;

  /**
   * If validation is enabled, this controls if publishing facts, that are not validatable (due to
   * missing meta-data or due to missing schema in the registry) are allowed to be published or
   * should be rejected. (Defaults to false)
   */
  boolean allowUnvalidatedPublish;

  /**
   * If a schema can be replaced by an updated version from the registry (not a good idea in
   * production environments)
   */
  boolean allowSchemaReplace;

  /**
   * Controls how long to block waiting for new notifications from the database (Postgres LISTEN/
   * NOTIFY mechanism). When this time exceeds the health of the database connection is checked.
   * After that waiting for new notifications is repeated.
   */
  @Min(5000)
  int factNotificationBlockingWaitTimeInMillis = 1000 * 15;

  /**
   * When Factcast did not receive any notifications after factNotificationBlockingWaitTimeInMillis
   * milliseconds it validates the health of the database connection. For this purpose it sends an
   * internal notification to the database and waits for the given time to receive back an answer.
   *
   * <p>If the time is exceeded the database connection is renewed.
   */
  @Min(50)
  int factNotificationMaxRoundTripLatencyInMillis = 200;

  /**
   * How much time to wait between invalidating and acquiring a new connection. Note: This parameter
   * is only applied in the part of Factcast which deals with receiving and forwarding database
   * notifications.
   */
  @Min(10)
  int factNotificationNewConnectionWaitTimeInMillis = 100;

  /**
   * If this is set to true, all process-internal caches are bypassed (unless they are essential,
   * like schemareg). That makes it possible to wipe the database between integration tests in order
   * to prevent side-effects.
   */
  boolean integrationTestMode;

  /** tail indexing feature state */
  boolean tailIndexingEnabled = true;

  /** defines, if tail indexes should enable the fastUpdate feature */
  boolean tailIndexingFastUpdateEnabled = true;

  /** parameter will only be used, if fastUpdate is enabled */
  int tailIndexingPendingListLimit = 4096;

  /**
   * the number of tail indexes to keep. The higher the number, the slower the inserts. Probably 2
   * or 3 is a good value unless you have a very high tail rebuild frequency and not permanently
   * connected applications (like offline clients for instance)
   */
  @Positive
  @Max(128)
  int tailGenerationsToKeep = 3;

  /** Minimum age of the youngest tail index, before a new one is created. Defaults to 7 days */
  Duration minimumTailAge = Duration.ofDays(7);

  /** do not change the default here, see PGTailIndexManagerImpl::triggerTailCreation */
  String tailManagementCron = "0 0 0 * * *";

  /**
   * Index creation can hang for a long time in case of many open transactions.
   *
   * <p>Abort after given timeout.
   *
   * <p>In case you want to give it a new try with every run, specify a time slighly shorter than
   * the time between two runs, e.g. 23h59m if the cron job runs 24 hours.
   */
  Duration tailCreationTimeout = Duration.ofDays(1).minusMinutes(1);

  /**
   * This is the number of threads we create for handling new subscriptions requests. It's
   * implemented via a fixed thread pool. As soon as the subscription request finishes or enters
   * phase 3 (follow) the thread is freed up again. In earlier versions we used the common FJP which
   * limits the parallelism to the number of cores - 1. If you ever encounter too much database load
   * or too high waiting time for subscriptions this can be an option.
   */
  int sizeOfThreadPoolForSubscriptions = 100;

  /**
   * This is the number of threads we create for handling buffered transformations. It's implemented
   * via work stealing thread pool. In early versions we used the common FJP which limits the
   * parallelism to the number of cores - 1.
   */
  int sizeOfThreadPoolForBufferedTransformations = 25;

  /**
   * Configures the FactStore to work in read-only mode. You cannot publish any events in this mode
   * and certain functionality like tail index generation or state token generation is disabled.
   *
   * <p>You can still use a persistent schema store and transformation cache, however they will work
   * in read-only mode. Additionally, liquibase is disabled.
   */
  boolean readOnlyModeEnabled;

  /**
   * Size of a chunk, that is used to fetch events from the store during CHUNKED_WITH_HOLD catchup
   * strategy.
   */
  @Positive
  @Max(1_000_000)
  @Min(1000)
  int chunkSize = 10000;

  /**
   * used to direct the enumerateTypes/Namespaces calls against the store directly, thus bypass the
   * schema-registry even it is configured. This is useful, if you want to see ns/types that are not
   * yet found in the registry, but exist in the factStore.
   */
  boolean enumerationDirectModeEnabled;

  @Valid @NestedConfigurationProperty
  LogSuppressionProperties logSuppression = new LogSuppressionProperties();

  /**
   * When true, fact queries ignore excluded facts via the migrated {@code exclusion_reason} column
   * on the fact table instead of relying on post query filtering based on a separate blacklist
   * table. Defaults to false.
   */
  boolean internalExclusionEnabled = false;

  public boolean isSchemaRegistryConfigured() {
    return schemaRegistryUrl != null;
  }

  public enum CatchupStrategy {
    CURSOR,
    CHUNKED_WITH_HOLD
  }

  CatchupStrategy catchupStrategy = CatchupStrategy.CURSOR;

  boolean catchupAsyncFetch = false; // might default to true in the future

  @Data
  public static class PublishBatch {
    boolean enabled = false;

    @Positive
    @Min(10)
    @Max(10000)
    int maxBatchSize = 500;

    // Allow nearby publications to share a transaction; zero disables the batching wait.
    @Min(0)
    @Max(10)
    long flushDelayMillis = 0;
  }

  @Valid public PublishBatch publishBatched = new PublishBatch();

  /**
   * When catching up, if production of a full notification of facts takes longer than this (10
   * seconds default, 2 seconds minimum), an additional flush is inserted into the pipelin in order
   * to send the notification as is to the client. This is done in order to balance parallelization
   * vs. network/compression efficiency
   */
  @Positive
  @Max(60000)
  @Min(AutoFlushingServerPipeline.AUTOFLUSH_CHECK_INTERVAL)
  int autoFlushDelay = 10000; // 10 seconds default

  @Positive
  @Min(5)
  @Max(50)
  long factNotificationPollLatencyInMillis = 25;

  @Positive
  @Min(500)
  @Max(60000)
  long factNotificationSafetyPollLatencyInMillis = 1000;

  @Getter
  @Setter
  public static class OffloadDataSourceProperties extends DataSourceProperties {
    boolean enabled;
  }

  @Valid OffloadDataSourceProperties offload = new OffloadDataSourceProperties();

  @Override
  public void afterPropertiesSet() throws Exception {
    if (integrationTestMode) {
      log.warn(
          "**** You are running in INTEGRATION TEST MODE. If you see this in production, "
              + "this would be a good time to panic. (See "
              + PROPERTIES_PREFIX
              + ".integrationTestMode) ****");
    }

    if (!isSchemaRegistryConfigured()) {
      log.warn(
          "**** SchemaRegistry-mode is disabled. Fact validation will not happen. This is"
              + " discouraged for production environments. You have been warned. ****");

    } else {
      if (!isValidationEnabled()) {
        log.warn(
            "**** SchemaRegistry-mode is enabled but validation of Facts is disabled. This is"
                + " discouraged for production environments. You have been warned. ****");
      }
    }
  }
}
