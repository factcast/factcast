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

import static org.mockito.Mockito.*;

import io.grpc.Status;
import java.util.UUID;
import org.factcast.core.store.CryptoKeyId;
import org.factcast.core.store.CryptoKeyStore;
import org.factcast.server.security.auth.FactCastAccount;
import org.factcast.server.security.auth.FactCastUser;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@TestPropertySource(properties = "factcast.security.enabled=false")
class UnsecuredCryptoKeyGrpcTest extends AbstractCryptoKeyGrpcTest {
  @MockitoBean CryptoKeyStore backend;
  @MockitoBean UserDetailsService users;

  @Test
  void deniesKeyCallsEvenIfTheFallbackIdentityHasKeyAccess() {
    var account = new FactCastAccount("security_disabled", null);
    when(users.loadUserByUsername("security_disabled"))
        .thenAnswer(ignored -> new FactCastUser(account, "security_disabled"));
    var client = client("publisher", "test-only");
    var keyId = new CryptoKeyId(UUID.randomUUID(), "AES", 256);

    assertStatus(Status.Code.PERMISSION_DENIED, () -> client.findKeyFor(keyId));
    assertStatus(Status.Code.PERMISSION_DENIED, () -> client.getOrCreateKeyFor(keyId));
    verifyNoInteractions(backend);
  }
}
