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

import com.vaadin.flow.router.AfterNavigationEvent;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.factcast.server.ui.views.LoginView;

// Only supply credentials intended for every visitor. Never infer them from server accounts.
@RequiredArgsConstructor
public final class DemoLogin {
  @NonNull private final String username;
  @NonNull private final String password;

  void prefill(AfterNavigationEvent event) {
    var params = event.getLocation().getQueryParameters();
    if (event.getActiveChain().getFirst() instanceof LoginView login
        && "true".equals(params.getSingleParameter("demo").orElse(null))
        && !params.getParameters().containsKey("error")) {
      login
          .getElement()
          .executeJs(
              """
              this.querySelector('vaadin-text-field').value = $0;
              this.querySelector('vaadin-password-field').value = $1;
              """,
              username,
              password);
    }
  }
}
