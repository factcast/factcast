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
package org.factcast.spring.boot.autoconfigure.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.google.common.eventbus.AsyncEventBus;
import com.google.common.eventbus.EventBus;
import io.micrometer.core.instrument.MeterRegistry;
import org.factcast.spring.boot.autoconfigure.store.redis.StoreNotificationRedisSubscriberAutoConfiguration;
import org.factcast.store.internal.DeduplicatingEventBus;
import org.factcast.store.internal.notification.StoreNotificationSubscriber;
import org.factcast.store.sub.redis.RedisNotificationSubscriber;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class PgFactStoreAutoConfigurationTest {
  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withInitializer(
              context ->
                  context.addBeanFactoryPostProcessor(
                      PgFactStoreAutoConfigurationTest::lazyStoreBeans))
          .withConfiguration(
              AutoConfigurations.of(
                  PgFactStoreAutoConfiguration.class,
                  DeduplicatingEventBusAutoConfiguration.class));

  private static void lazyStoreBeans(ConfigurableListableBeanFactory factory) {
    // Keep the real bean conditions and ordering without starting database-backed services.
    for (String name : factory.getBeanDefinitionNames()) {
      BeanDefinition bean = factory.getBeanDefinition(name);
      if (bean.getRole() == BeanDefinition.ROLE_APPLICATION
          && !factory.isTypeMatch(name, EventBus.class)) {
        bean.setLazyInit(true);
      }
    }
  }

  @Test
  void usesRegularBusWithoutSubscriber() {
    runner.run(context -> assertListener(context, AsyncEventBus.class));
  }

  @Test
  void usesDeduplicatingBusWithRedisSubscriber() {
    runner
        .withConfiguration(
            AutoConfigurations.of(StoreNotificationRedisSubscriberAutoConfiguration.class))
        .withBean(RedissonClient.class, () -> mock(RedissonClient.class))
        .run(
            context -> {
              assertThat(context.getBean(StoreNotificationSubscriber.class))
                  .isInstanceOf(RedisNotificationSubscriber.class);
              assertListener(context, DeduplicatingEventBus.class);
            });
  }

  @Test
  void respectsUserProvidedBusWithSubscriber() {
    EventBus bus = new EventBus();
    runner
        .withBean(EventBus.class, () -> bus)
        .withBean(StoreNotificationSubscriber.class, () -> new StoreNotificationSubscriber() {})
        .run(
            context -> {
              assertThat(context).hasSingleBean(EventBus.class);
              assertThat(context.getBean(EventBus.class)).isSameAs(bus);
            });
  }

  private static void assertListener(
      AssertableApplicationContext context, Class<? extends EventBus> type) {
    // Checking the counter alone would miss duplicate buses because Micrometer keeps the first one.
    assertThat(context).hasSingleBean(EventBus.class);
    assertThat(context.getBean(EventBus.class)).isExactlyInstanceOf(type);
    assertThat(
            context
                .getBean(MeterRegistry.class)
                .find("executor.completed")
                .tag("name", "pg-listener")
                .functionCounter())
        .isNotNull();
  }
}
