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
package org.factcast.server.ui.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.vaadin.flow.server.UIInitListener;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class DemoLoginTest {
  private final ApplicationContextRunner ui =
      new ApplicationContextRunner().withUserConfiguration(SecurityConfiguration.DemoMode.class);

  @Test
  void defaultAndExplicitlyDisabledModesNeverRegisterThePrefillListener() {
    var demo = ui.withBean(DemoLogin.class, () -> new DemoLogin("viewer", "example"));
    demo.run(context -> assertThat(context).doesNotHaveBean(UIInitListener.class));
    demo.withPropertyValues("factcast.ui.demo-mode=false")
        .run(context -> assertThat(context).doesNotHaveBean(UIInitListener.class));
  }

  @Test
  void enablingDemoModeAlsoRequiresDedicatedCredentials() {
    var enabled = ui.withPropertyValues("factcast.ui.demo-mode=true");
    enabled.run(context -> assertThat(context).doesNotHaveBean(UIInitListener.class));
    enabled
        .withBean(DemoLogin.class, () -> new DemoLogin("viewer", "example"))
        .run(context -> assertThat(context).hasSingleBean(UIInitListener.class));
  }
}
