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
package org.factcast.server.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.*;

import io.grpc.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.factcast.client.grpc.*;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.core.store.FactStore;
import org.factcast.grpc.api.CompressionCodecs;
import org.factcast.grpc.api.gen.RemoteFactStoreGrpc;
import org.factcast.grpc.api.gen.RemoteFactStoreGrpc.RemoteFactStoreBlockingStub;
import org.factcast.server.security.CommonSecurityConfiguration;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.grpc.server.autoconfigure.GrpcServerAutoConfiguration;
import org.springframework.boot.grpc.server.autoconfigure.security.GrpcServerSecurityAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.grpc.server.lifecycle.GrpcServerLifecycle;

@SpringBootTest(
    classes = AbstractCryptoKeyGrpcTest.Config.class,
    properties = {
      "spring.grpc.server.port=0",
      "factcast.access.secrets.publisher=test-only",
      "factcast.access.secrets.reader=test-only",
      "factcast.access.secrets.disabled=test-only",
      "factcast.access.secrets.events=test-only"
    })
abstract class AbstractCryptoKeyGrpcTest {
  @Autowired GrpcServerLifecycle server;
  @Autowired CompressionCodecs codecs;
  private ManagedChannel channel;

  @BeforeEach
  void connect() {
    channel =
        Grpc.newChannelBuilderForAddress(
                "localhost", server.getPort(), InsecureChannelCredentials.create())
            .build();
  }

  @AfterEach
  void disconnect() throws InterruptedException {
    if (channel != null) {
      channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }
  }

  RemoteFactStoreBlockingStub rawClient(String user, String password) {
    return RemoteFactStoreGrpc.newBlockingStub(channel)
        .withCallCredentials(BasicAuthCallCredentials.of(user, password))
        .withDeadlineAfter(10, TimeUnit.SECONDS);
  }

  FactStore client(String user, String password) {
    var factory = mock(FactCastGrpcChannelFactory.class);
    when(factory.createChannel("factstore")).thenReturn(channel);
    var properties = new FactCastGrpcClientProperties();
    properties.setUser(user);
    properties.setPassword(password);
    return new GrpcFactStore(factory, Optional.empty(), properties, codecs, user);
  }

  static void assertStatus(Status.Code code, ThrowingCallable operation) {
    assertThatThrownBy(operation)
        .isInstanceOfSatisfying(
            StatusRuntimeException.class,
            ex -> assertThat(ex.getStatus().getCode()).isEqualTo(code));
  }

  @Configuration(proxyBeanMethods = false)
  @ImportAutoConfiguration({
    GrpcServerAutoConfiguration.class,
    GrpcServerSecurityAutoConfiguration.class,
    SslAutoConfiguration.class
  })
  @Import({
    FactCastGrpcServerConfiguration.class,
    FactCastSecurityConfiguration.class,
    CommonSecurityConfiguration.class
  })
  static class Config {
    @Bean
    FactStore factStore(CryptoKeyStore keys) {
      return mock(FactStore.class, delegatesTo(keys));
    }

    @Bean
    SimpleMeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }

    @Bean
    CompressorRegistry compressorRegistry() {
      return CompressorRegistry.getDefaultInstance();
    }
  }
}
