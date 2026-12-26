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
package org.factcast.core.snap.mongo;

import static java.util.UUID.randomUUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.factcast.core.snap.mongo.MongoDbSnapshotCache.METADATA_EXPIRE_AT_FIELD;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.model.Updates;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.bson.Document;
import org.factcast.factus.projection.Aggregate;
import org.factcast.factus.serializer.ProjectionMetaData;
import org.factcast.factus.serializer.SnapshotSerializerId;
import org.factcast.factus.snapshot.SnapshotData;
import org.factcast.factus.snapshot.SnapshotIdentifier;
import org.factcast.test.IntegrationTest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;

/** Runs a {@link MongoDbSnapshotCache} against a real MongoDB replica set. */
@Testcontainers
@IntegrationTest
class MongoDbSnapshotCacheIntegrationTest {

  private static final String DATABASE = "factcast";

  @Container static final MongoDBContainer mongo = new MongoDBContainer("mongo:7.0");

  private static MongoClient client;
  private MongoDbSnapshotCache underTest;

  @BeforeAll
  static void connect() {
    client = MongoClients.create(mongo.getReplicaSetUrl());
  }

  @AfterAll
  static void disconnect() {
    client.close();
  }

  @BeforeEach
  void setUp() {
    underTest = new MongoDbSnapshotCache(client, DATABASE, new MongoDbSnapshotProperties());
  }

  @Test
  void simpleSnapshotRoundtrip() {
    SnapshotIdentifier id = SnapshotIdentifier.of(TestAggregate.class, randomUUID());

    // initially empty
    assertThat(underTest.find(id)).isEmpty();

    // set and retrieve
    underTest.store(
        id, new SnapshotData("foo".getBytes(), SnapshotSerializerId.of("narf"), randomUUID()));
    Optional<SnapshotData> snapshot = underTest.find(id);
    assertThat(snapshot).isNotEmpty();
    assertThat(snapshot.get().serializedProjection()).isEqualTo("foo".getBytes());

    // overwrite and retrieve
    underTest.store(
        id, new SnapshotData("bar".getBytes(), SnapshotSerializerId.of("narf"), randomUUID()));
    snapshot = underTest.find(id);
    assertThat(snapshot).isNotEmpty();
    assertThat(snapshot.get().serializedProjection()).isEqualTo("bar".getBytes());

    // clear and make sure, it is cleared
    underTest.remove(id);
    assertThat(underTest.find(id)).isEmpty();
  }

  @Test
  void removesExpiredSnapshots() {
    SnapshotIdentifier id = SnapshotIdentifier.of(TestAggregate.class, randomUUID());
    underTest.store(
        id, new SnapshotData("foo".getBytes(), SnapshotSerializerId.of("narf"), randomUUID()));

    // Check the stored file directly: find() would refresh the expiry date asynchronously and
    // could overwrite the date set below.
    var files = client.getDatabase(DATABASE).getCollection("factus_snapshots.files");
    Document query = new Document("filename", underTest.getFileName(id));
    assertThat(files.countDocuments(query)).isOne();

    // mark it as expired 30 days ago
    files.updateMany(
        query, Updates.set(METADATA_EXPIRE_AT_FIELD, Instant.now().minus(30, ChronoUnit.DAYS)));

    underTest.cleanupOldSnapshots();

    assertThat(files.countDocuments(query)).isZero();
    assertThat(underTest.find(id)).isEmpty();
  }

  @ProjectionMetaData(revisionId = "1")
  static class TestAggregate extends Aggregate {}
}
