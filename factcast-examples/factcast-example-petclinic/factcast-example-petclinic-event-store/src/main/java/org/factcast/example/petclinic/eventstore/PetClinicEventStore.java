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
package org.factcast.example.petclinic.eventstore;

import org.factcast.server.security.auth.FactCastSecretProperties;
import org.factcast.server.ui.config.DemoLogin;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootApplication
public class PetClinicEventStore {

  public static void main(String[] args) {
    SpringApplication.run(PetClinicEventStore.class, args);
  }

  // Spring Boot starts a fresh database for each run and supplies the JDBC connection details.
  @Bean
  @ServiceConnection
  PostgreSQLContainer postgres() {
    return new PostgreSQLContainer("postgres:15");
  }

  // Only the read-only example account may be offered on the login screen.
  @Bean
  @Lazy
  DemoLogin demoLogin(FactCastSecretProperties secrets) {
    return new DemoLogin("viewer", secrets.getSecrets().get("viewer"));
  }
}
