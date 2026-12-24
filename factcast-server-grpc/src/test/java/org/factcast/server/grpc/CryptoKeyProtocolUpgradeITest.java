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
package org.factcast.server.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

import io.grpc.*;
import io.grpc.stub.StreamObserver;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.factcast.client.grpc.FactCastGrpcChannelFactory;
import org.factcast.client.grpc.FactCastGrpcClientProperties;
import org.factcast.client.grpc.GrpcFactStore;
import org.factcast.client.grpc.IncompatibleProtocolVersions;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.grpc.api.CompressionCodecs;
import org.factcast.grpc.api.conv.ProtoConverter;
import org.factcast.grpc.api.conv.ProtocolVersion;
import org.factcast.grpc.api.conv.ServerConfig;
import org.factcast.grpc.api.gen.FactStoreProto.*;
import org.factcast.grpc.api.gen.RemoteFactStoreGrpc.RemoteFactStoreImplBase;
import org.factcast.test.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@IntegrationTest
class CryptoKeyProtocolUpgradeITest {
  @Test
  @Timeout(30)
  void longLivedClientDiscoversKeySupportAfterTransportReconnect() throws Exception {
    withReconnectedClient(
        new Endpoint(8),
        new Endpoint(9),
        client -> {
          var id = new CryptoKeyId(UUID.randomUUID(), "AES", 256);
          assertThat(client.findKeyFor(id)).isEmpty();
          assertThat(client.findKeyFor(id)).isEmpty();
        });
  }

  @Test
  @Timeout(30)
  void longLivedClientRechecksKeySupportAfterRollback() throws Exception {
    withReconnectedClient(
        new Endpoint(9),
        new Endpoint(8),
        client -> {
          var id = new CryptoKeyId(UUID.randomUUID(), "AES", 256);
          var failure = assertThrows(StatusRuntimeException.class, () -> client.findKeyFor(id));
          assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.UNIMPLEMENTED);
          assertThrows(IncompatibleProtocolVersions.class, () -> client.getOrCreateKeyFor(id));
          assertThrows(IncompatibleProtocolVersions.class, () -> client.findKeyFor(id));
          assertThat(client.currentTime()).isEqualTo(8);
        });
  }

  private void withReconnectedClient(
      Endpoint initial, Endpoint replacement, Consumer<GrpcFactStore> check) throws Exception {
    Server server = initial.start(0);
    int port = server.getPort();
    var channel =
        Grpc.newChannelBuilderForAddress("localhost", port, InsecureChannelCredentials.create())
            .build();
    try {
      var factory = mock(FactCastGrpcChannelFactory.class);
      when(factory.createChannel("factstore")).thenReturn(channel);
      var client =
          new GrpcFactStore(
              factory,
              Optional.empty(),
              new FactCastGrpcClientProperties(),
              new CompressionCodecs(CompressorRegistry.getDefaultInstance()),
              "upgrade-test");
      assertThat(client.currentTime()).isEqualTo(initial.minor);
      assertThat(initial.handshakes.get()).isOne();

      // Reconnect the transport without triggering a FactStore failure or resetting its cache.
      server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
      server = replacement.start(port);
      channel.enterIdle();
      assertThat(client.currentTime()).isEqualTo(replacement.minor);
      assertThat(replacement.handshakes.get()).isZero();

      check.accept(client);
      assertThat(replacement.handshakes.get()).isOne();
    } finally {
      channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
      server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }
  }

  private static final class Endpoint extends RemoteFactStoreImplBase {
    private final int minor;
    private final ProtoConverter converter = new ProtoConverter();
    private final AtomicInteger handshakes = new AtomicInteger();

    Endpoint(int minor) {
      this.minor = minor;
    }

    Server start(int port) throws IOException {
      return Grpc.newServerBuilderForPort(port, InsecureServerCredentials.create())
          .addService(this)
          .build()
          .start();
    }

    @Override
    public void handshake(MSG_Empty request, StreamObserver<MSG_ServerConfig> response) {
      handshakes.incrementAndGet();
      response.onNext(
          converter.toProto(ServerConfig.of(ProtocolVersion.of(1, minor, 0), Map.of())));
      response.onCompleted();
    }

    @Override
    public void currentTime(MSG_Empty request, StreamObserver<MSG_CurrentDatabaseTime> response) {
      // Identify which endpoint served the ordinary call.
      response.onNext(converter.toProtoTime(minor));
      response.onCompleted();
    }

    @Override
    public void findKey(MSG_CryptoKeyRequest request, StreamObserver<MSG_CryptoKey> response) {
      if (minor == 8) {
        super.findKey(request, response);
        return;
      }
      response.onNext(MSG_CryptoKey.getDefaultInstance());
      response.onCompleted();
    }
  }
}
