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
import static org.mockito.Mockito.mock;

import nl.altindag.log.LogCaptor;
import org.factcast.server.security.CommonSecurityConfiguration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.grpc.server.autoconfigure.security.GrpcServerSecurityAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.grpc.server.GrpcServerFactory;
import org.springframework.grpc.server.security.AuthenticationProcessInterceptor;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;

class FactCastSecurityConfigurationTest {
  private static final String PROVIDER_WARNING =
      "Global AuthenticationManager configured with an AuthenticationProvider bean";

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void startsWithoutGlobalAuthenticationProviderWarning(boolean securityEnabled) {
    try (var logs = LogCaptor.forName(AuthenticationConfiguration.class.getPackageName())) {
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(GrpcServerSecurityAutoConfiguration.class))
          .withUserConfiguration(
              CommonSecurityConfiguration.class, FactCastSecurityConfiguration.class)
          .withBean(UserDetailsService.class, InMemoryUserDetailsManager::new)
          .withBean(GrpcServerFactory.class, () -> mock(GrpcServerFactory.class))
          .withPropertyValues("factcast.security.enabled=" + securityEnabled)
          .run(
              context -> assertThat(context).hasSingleBean(AuthenticationProcessInterceptor.class));

      assertThat(logs.getWarnLogs()).noneMatch(message -> message.startsWith(PROVIDER_WARNING));
    }
  }
}
