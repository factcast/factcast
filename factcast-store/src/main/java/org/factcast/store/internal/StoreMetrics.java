/*
 * Copyright © 2017-2021 factcast.org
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
package org.factcast.store.internal;

import lombok.NonNull;

public class StoreMetrics {

  static final String DURATION_METRIC_NAME = "factcast.store.timer";

  static final String METER_METRIC_NAME = "factcast.store.meter";

  public static final String TAG_STORE_KEY = "store";

  public static final String TAG_STORE_VALUE = "pgsql";

  static final String TAG_OPERATION_KEY = "operation";

  static final String TAG_EXCEPTION_KEY = "exception";

  static final String TAG_EXCEPTION_VALUE_NONE = "None";

  static final String TAG_FETCHING_MODE_KEY = "fetchingMode";

  static final String TAG_FETCHING_MODE_FROM_SCRATCH_VALUE = "fromScratch";

  static final String TAG_FETCHING_MODE_FROM_SERIAL_VALUE = "fromSerial";

  public enum OP implements MetricName {
    PUBLISH("publish"),
    PUBLICATION_QUEUE_WAIT("publicationQueueWait"),
    PUBLICATION_BACKLOG_IDLE("publicationBacklogIdle"),
    PUBLICATION_TRANSACTION("publicationTransaction"),
    PUBLICATION_LOCK("publicationLock"),

    SUBSCRIBE_FOLLOW("subscribe-follow"),

    SUBSCRIBE_CATCHUP("subscribe-catchup"),

    FETCH_BY_ID("fetchById"),
    FETCH_BY_SER("fetchBySer"),

    SERIAL_OF("serialOf"),

    ENUMERATE_NAMESPACES("enumerateNamespaces"),

    ENUMERATE_TYPES("enumerateTypes"),

    ENUMERATE_VERSIONS("enumerateVersions"),

    GET_STATE_FOR("getStateFor"),

    PUBLISH_IF_UNCHANGED("publishIfUnchanged"),

    INVALIDATE_STATE_TOKEN("invalidateStateToken"),

    NOTIFY_ROUNDTRIP("notifyRoundTripLatency"),

    RESULT_STREAM_START("resultStreamStart"),
    ADVANCE_FACT_STREAM_HORIZON("advanceFactStreamHorizon"),
    SELECT_DISTINCT_NOTIFICATIONS("selectDistinctNotifications");

    @NonNull final String name;

    OP(@NonNull String op) {
      name = op;
    }

    @Override
    public String getName() {
      return name;
    }
  }

  public enum EVENT implements MetricName {
    QUEUED_PUBLICATIONS_COMMITTED("queuedPublicationsCommitted"),
    QUEUED_FACTS_COMMITTED("queuedFactsCommitted"),
    PUBLICATION_BATCH_FALLBACK("publicationBatchFallback"),
    MISSED_ROUNDTRIP("missedRoundtrip"),
    UNSUCCESSFUL_CONDITIONAL_PUBLISH("unsuccessfulConditionalPublish"),
    FACTS_SENT("factsSent");

    @NonNull final String name;

    EVENT(@NonNull String event) {
      name = event;
    }

    @Override
    public String getName() {
      return name;
    }
  }

  public enum VALUE implements MetricName {
    PUBLICATION_BATCH_ENTRIES("publicationBatchEntries"),
    PUBLICATION_BATCH_FACTS("publicationBatchFacts"),
    CATCHUP_TRANSFORMATION_RATIO("catchupTransformationRatio"),
    TAIL_INDICES("tailIndices"),
    NOTIFICATIONS_PER_FETCH("notificationsPerFetch");

    @NonNull final String name;

    VALUE(@NonNull String v) {
      name = v;
    }

    @Override
    public String getName() {
      return name;
    }
  }

  private StoreMetrics() {}
}
