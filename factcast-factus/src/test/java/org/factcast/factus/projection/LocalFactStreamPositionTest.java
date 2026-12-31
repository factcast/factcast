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
package org.factcast.factus.projection;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Modifier;
import org.junit.jupiter.api.Test;

class LocalFactStreamPositionTest {
  @Test
  void publishesPositionUpdatesToReadersWithoutTheWriteToken() throws NoSuchFieldException {
    // A polling test can pass by chance even when the Java memory model allows stale reads.
    var position = LocalFactStreamPosition.class.getDeclaredField("factStreamPosition");
    assertThat(Modifier.isVolatile(position.getModifiers()))
        .as("Factus.waitFor reads the local position outside the projection's write lock")
        .isTrue();
  }
}
