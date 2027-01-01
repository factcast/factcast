/*
 * Copyright © 2017-2023 factcast.org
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
package org.factcast.server.ui.config;

import com.vaadin.flow.server.UIInitListener;
import com.vaadin.flow.spring.security.VaadinSecurityConfigurer;
import lombok.extern.slf4j.Slf4j;
import org.factcast.server.ui.views.LoginView;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;

@Slf4j
@Configuration
@EnableWebSecurity
public class SecurityConfiguration {
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(name = "factcast.ui.demo-mode", havingValue = "true")
  static class DemoMode {
    @Bean
    @ConditionalOnBean(DemoLogin.class)
    UIInitListener demoLoginListener(DemoLogin demoLogin) {
      log.warn("Server UI demo mode exposes the demo login credentials to every visitor.");
      return init -> init.getUI().addAfterNavigationListener(demoLogin::prefill);
    }
  }

  @Bean
  SecurityFilterChain securityFilterChain(HttpSecurity http) {
    return http.authorizeHttpRequests(registry -> registry.requestMatchers("/files/**").permitAll())
        .with(
            VaadinSecurityConfigurer.vaadin(), configurer -> configurer.loginView(LoginView.class))
        .build();
  }
}
