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
package org.factcast.store.registry.validation.jsonschema.upgrade;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.time.Duration;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

/**
 * Opens documents the way everit's DefaultSchemaClient does, but with timeouts. Follows up to
 * {@value #MAX_REDIRECTS} redirects, which may be relative.
 */
@UtilityClass
class RemoteDocuments {

  private static final int TIMEOUT_MILLIS = (int) Duration.ofSeconds(10).toMillis();
  private static final int MAX_REDIRECTS = 5;

  static InputStream open(@NonNull URI uri) throws IOException {
    URL url = uri.toURL();
    for (int i = 0; i <= MAX_REDIRECTS; i++) {
      URLConnection connection = url.openConnection();
      connection.setConnectTimeout(TIMEOUT_MILLIS);
      connection.setReadTimeout(TIMEOUT_MILLIS);
      // the JDK does not follow redirects from http to https
      String location = connection.getHeaderField("Location");
      if (location == null) {
        return connection.getInputStream();
      }
      if (connection instanceof HttpURLConnection http) {
        http.disconnect();
      }
      url = new URL(url, location);
    }
    throw new IOException("Too many redirects for " + uri);
  }
}
