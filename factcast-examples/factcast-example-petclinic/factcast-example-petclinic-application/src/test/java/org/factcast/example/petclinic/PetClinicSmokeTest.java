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
package org.factcast.example.petclinic;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jsoup.Jsoup;
import org.jsoup.nodes.FormElement;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("integration")
class PetClinicSmokeTest {
  private static final String HOST = "127.0.0.1";

  @Test
  void packagedApplicationReadsAndWritesThroughTheSecuredEventStore() throws Exception {
    String password = UUID.randomUUID().toString();
    int grpc = availablePort();
    int ui;
    do {
      ui = availablePort();
    } while (ui == grpc);
    try (var store =
        start(
            "petclinic.store.jar",
            password,
            "--server.port=" + ui,
            "--spring.grpc.server.port=" + grpc)) {
      store.awaitListening(grpc);
      store.awaitListening(ui);
      String serverUi = "http://" + HOST + ":" + ui + "/";
      int http = availablePort();
      try (var app =
          start(
              "petclinic.application.jar",
              password,
              "--server.port=" + http,
              "--petclinic.server-ui-url=" + serverUi,
              "--spring.grpc.client.channel.factstore.target=static://" + HOST + ":" + grpc)) {
        app.awaitListening(http);
        String clinic = "http://" + HOST + ":" + http;
        var link = Jsoup.connect(clinic).get().expectFirst("footer a");
        assertThat(link.attr("href")).isEqualTo(serverUi + "login?demo=true");
        checkServerUi(serverUi, password);
        checkClinic(clinic);
      }
    }
  }

  private static void checkServerUi(String base, String password) throws IOException {
    var session = Jsoup.newSession();
    String login = base + "login";
    assertThat(session.newRequest(base).get().location()).isEqualTo(login);
    var rejected =
        session.newRequest(login).data("username", "petclinic", "password", "wrong").post();
    assertThat(rejected.location()).isEqualTo(login + "?error");

    session.newRequest(login).data("username", "petclinic", "password", password).post();
    assertThat(session.newRequest(base).get().location()).isEqualTo(base);
  }

  private static void checkClinic(String base) throws IOException {
    // The store can accept connections before its startup runner has published the seed data.
    await("seeded clinic")
        .atMost(30, SECONDS)
        .untilAsserted(
            () -> {
              var maya = Jsoup.connect(base + "/owners?lastName=Ortiz").get();
              assertThat(maya.text()).contains("Maya Ortiz", "Pip", "Annual checkup");
            });

    // Submit the rendered form with its session cookie and hidden CSRF token.
    var page = Jsoup.connect(base + "/owners/new").get();
    var form = (FormElement) page.expectFirst("#owner-form");
    form.expectFirst("[name=firstName]").val("Jo");
    form.expectFirst("[name=lastName]").val("Linden");
    form.expectFirst("[name=address]").val("2 Main St");
    form.expectFirst("[name=city]").val("London");
    form.expectFirst("[name=telephone]").val("1234567890");
    var registered = form.submit().post();
    assertThat(registered.text()).contains("Owner added.", "Jo Linden");

    // A separate browser session must find the same record through the owner projection.
    var found = Jsoup.connect(base + "/owners?lastName=Linden").get();
    assertThat(found.location()).isEqualTo(registered.location());
    assertThat(found.text()).contains("Jo Linden", "2 Main St", "London", "1234567890");
  }

  private static int availablePort() throws IOException {
    try (var socket = new ServerSocket(0, 1, InetAddress.getByName(HOST))) {
      return socket.getLocalPort();
    }
  }

  private static RunningJar start(String property, String password, String... options)
      throws IOException {
    var jar = Path.of(System.getProperty(property));
    assertThat(jar).isRegularFile();
    var java = Path.of(System.getProperty("java.home"), "bin", "java");
    var command = new ArrayList<>(List.of(java.toString(), "-jar", jar.toString()));
    command.addAll(List.of(options));
    var builder = new ProcessBuilder(command).redirectErrorStream(true);
    builder.environment().put("FACTCAST_ACCESS_SECRETS_PETCLINIC", password);
    var process = builder.start();
    var logs =
        Thread.startVirtualThread(() -> process.inputReader().lines().forEach(System.out::println));
    return new RunningJar(process, jar, logs);
  }

  private record RunningJar(Process process, Path jar, Thread logs) implements AutoCloseable {
    void awaitListening(int port) {
      await(jar.getFileName() + " on port " + port)
          .atMost(120, SECONDS)
          .failFast(jar + " exited during startup", () -> !process.isAlive())
          .ignoreException(ConnectException.class)
          .until(
              () -> {
                try (var socket = new Socket(HOST, port)) {
                  return socket.isConnected();
                }
              });
    }

    @Override
    public void close() throws InterruptedException {
      // Signal the JVM through its handle so the log pipe stays open during Spring shutdown.
      process.toHandle().destroy();
      if (!process.waitFor(15, SECONDS)) {
        process.toHandle().destroyForcibly();
        assertThat(process.waitFor(5, SECONDS)).as("Stopped %s", jar).isTrue();
      }
      logs.join(1000);
    }
  }
}
