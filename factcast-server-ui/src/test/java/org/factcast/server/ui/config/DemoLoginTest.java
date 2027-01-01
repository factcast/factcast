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
import static org.mockito.Mockito.*;

import com.vaadin.flow.component.HasElement;
import com.vaadin.flow.dom.Element;
import com.vaadin.flow.router.AfterNavigationEvent;
import com.vaadin.flow.router.Location;
import com.vaadin.flow.server.UIInitListener;
import java.util.List;
import org.factcast.server.ui.views.LoginView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class DemoLoginTest {
  private final DemoLogin demoLogin = new DemoLogin("viewer", "example");
  private final ApplicationContextRunner ui =
      new ApplicationContextRunner().withUserConfiguration(SecurityConfiguration.DemoMode.class);

  @Test
  void prefillsBothFieldsWithoutSubmittingTheLoginForm() {
    var login = mock(LoginView.class);
    var element = mock(Element.class);
    when(login.getElement()).thenReturn(element);

    demoLogin.prefill(navigation(login, "login?demo=true"));

    var script = ArgumentCaptor.forClass(String.class);
    verify(element).executeJs(script.capture(), eq("viewer"), eq("example"));
    assertThat(script.getValue())
        .contains("querySelector('vaadin-text-field').value = $0")
        .contains("querySelector('vaadin-password-field').value = $1")
        .doesNotContain("submit", "click", "viewer", "example");
  }

  @ParameterizedTest
  @ValueSource(strings = {"login", "login?demo=false", "login?demo=true&error"})
  void leavesTheFormUntouchedWithoutOptInOrAfterAFailedLogin(String location) {
    var login = mock(LoginView.class);

    demoLogin.prefill(navigation(login, location));

    verifyNoInteractions(login);
  }

  @Test
  void ignoresDemoFlagOnOtherViews() {
    var otherView = mock(HasElement.class);

    demoLogin.prefill(navigation(otherView, "facts?demo=true"));

    verifyNoInteractions(otherView);
  }

  private AfterNavigationEvent navigation(HasElement view, String location) {
    var event = mock(AfterNavigationEvent.class);
    when(event.getLocation()).thenReturn(new Location(location));
    when(event.getActiveChain()).thenReturn(List.of(view));
    return event;
  }

  @Test
  void defaultAndExplicitlyDisabledModesNeverRegisterThePrefillListener() {
    var demo = ui.withBean(DemoLogin.class, () -> demoLogin);
    demo.run(context -> assertThat(context).doesNotHaveBean(UIInitListener.class));
    demo.withPropertyValues("factcast.ui.demo-mode=false")
        .run(context -> assertThat(context).doesNotHaveBean(UIInitListener.class));
  }

  @Test
  void enablingDemoModeAlsoRequiresDedicatedCredentials() {
    var enabled = ui.withPropertyValues("factcast.ui.demo-mode=true");
    enabled.run(context -> assertThat(context).doesNotHaveBean(UIInitListener.class));
    enabled
        .withBean(DemoLogin.class, () -> demoLogin)
        .run(context -> assertThat(context).hasSingleBean(UIInitListener.class));
  }
}
