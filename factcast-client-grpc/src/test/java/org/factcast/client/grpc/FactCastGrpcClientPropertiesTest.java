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
package org.factcast.client.grpc;

import static org.assertj.core.api.Assertions.assertThat;

import org.factcast.grpc.api.GrpcConstants;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.unit.DataSize;

public class FactCastGrpcClientPropertiesTest {
  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(ClientPropertiesConfiguration.class);

  @Test
  void defaultsToGrpcMessageSize() {
    runner.run(
        context -> {
          var properties = context.getBean(FactCastGrpcClientProperties.class);
          assertThat(properties.maxInboundMessageSizeInBytes())
              .isEqualTo(GrpcConstants.DEFAULT_CLIENT_INBOUND_MESSAGE_SIZE);
        });
  }

  @ParameterizedTest
  @CsvSource({"16MB, 16", "16777216, 16", "1MB, 2", "33MB, 32", "4GB, 32"})
  void bindsAndLimitsMessageSize(String configured, int expectedMegabytes) {
    runner
        .withPropertyValues("factcast.grpc.client.max-inbound-message-size=" + configured)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              var properties = context.getBean(FactCastGrpcClientProperties.class);
              assertThat(properties.getMaxInboundMessageSize())
                  .isEqualTo(DataSize.ofMegabytes(expectedMegabytes));
              assertThat(properties.maxInboundMessageSizeInBytes())
                  .isEqualTo(expectedMegabytes * 1024 * 1024);
            });
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(FactCastGrpcClientProperties.class)
  static class ClientPropertiesConfiguration {}
}
