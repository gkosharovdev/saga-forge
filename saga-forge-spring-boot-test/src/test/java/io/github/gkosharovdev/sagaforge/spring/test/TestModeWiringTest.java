package io.github.gkosharovdev.sagaforge.spring.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.event.EventPublisher;
import io.github.gkosharovdev.sagaforge.core.spi.HandlerInstanceProvider;
import io.github.gkosharovdev.sagaforge.core.spi.SagaContextStore;
import io.github.gkosharovdev.sagaforge.core.spi.SagaObjectProvider;
import io.github.gkosharovdev.sagaforge.core.spi.StorageProvider;
import io.github.gkosharovdev.sagaforge.core.spi.TransactionBoundary;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStore;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.spring.actuator.SagaForgeEndpoint;
import io.github.gkosharovdev.sagaforge.spring.actuator.SagasEndpoint;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp;
import io.github.gkosharovdev.sagaforge.test.FixtureClock;
import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * {@code specs/020-spring-context-tests} T019, T026: what the test mode assembles and what it
 * leaves out (FR-005, FR-006, FR-016).
 */
class TestModeWiringTest {

  @Test
  @DisplayName("the test mode assembles in-memory plug-ins around the starter's runtime")
  void assemblesInMemoryPlugIns() {
    List<String> logged = new ArrayList<>();
    Logger logger = Logger.getLogger("io.github.gkosharovdev.sagaforge.spring.test");
    Handler handler =
        new Handler() {
          @Override
          public void publish(LogRecord record) {
            logged.add(record.getMessage());
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    logger.addHandler(handler);
    try (ConfigurableApplicationContext context = TestApps.run(OrderTestApp.class)) {
      assertThat(context.getBean(StorageProvider.class).getClass().getName())
          .startsWith("io.github.gkosharovdev.sagaforge.test.");
      assertThat(context.getBean(SagaContextStore.class).getClass().getName())
          .startsWith("io.github.gkosharovdev.sagaforge.test.");
      assertThat(context.getBean(TransactionBoundary.class))
          .isInstanceOf(TestTransactionBoundary.class);
      assertThat(context.getBean(PlatformTransactionManager.class))
          .isInstanceOf(InMemoryTransactionManager.class);
      assertThat(context.getBean(Clock.class)).isInstanceOf(FixtureClock.class);
      assertThat(context.getBean(SagaRuntime.class).isStarted()).isTrue();
      assertThat(context.getBeansOfType(CommandGateway.class)).hasSize(1);
      assertThat(context.getBeansOfType(EventPublisher.class)).hasSize(1);
      assertThat(context.getBeansOfType(SagaObjectProvider.class)).hasSize(1);
      assertThat(context.getBeansOfType(HandlerInstanceProvider.class)).hasSize(1);
      assertThat(SagaForgeTestMode.fixture(context)).isSameAs(context.getBean(SagaFixture.class));

      assertThat(context.getBeanNamesForType(MessageStore.class)).isEmpty();
      for (String absent :
          List.of(
              "io.github.gkosharovdev.sagaforge.transport.inmemory.InMemoryTransport",
              "io.github.gkosharovdev.sagaforge.spring.transport.TransportLifecycle",
              "io.github.gkosharovdev.sagaforge.spring.storage.SchemaInitializer")) {
        assertThat(beansOfClassName(context, absent)).as(absent).isEmpty();
      }
      assertThat(logged)
          .anySatisfy(
              line ->
                  assertThat(line)
                      .startsWith(
                          "saga.testMode storage=in-memory delivery=synchronous"
                              + " transactions=in-memory clock="));
    } finally {
      logger.removeHandler(handler);
    }
  }

  @Test
  @DisplayName("the same application without the switch fails for want of storage")
  void withoutSwitchNoStorage() {
    assertThatThrownBy(() -> TestApps.plain(OrderTestApp.class).run())
        .hasStackTraceContaining("storage");
  }

  @Test
  @DisplayName("the fixture is refused where the test mode is not active")
  void fixtureNeedsTestMode() {
    try (ConfigurableApplicationContext context =
        new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
      context.refresh();
      assertThatThrownBy(() -> SagaForgeTestMode.fixture(context))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("not active");
    }
  }

  @Test
  @DisplayName("with Actuator the sagas endpoint lists instances; the sagaforge endpoint is absent")
  void sagasEndpoint() {
    try (ConfigurableApplicationContext context =
        TestApps.run(
            OrderTestApp.class,
            "management.endpoints.web.exposure.include=sagas",
            "management.endpoints.access.default=read-only")) {
      context.getBean(OrderTestApp.OrderService.class).place("o-1");

      assertThat(context.getBeanNamesForType(SagaForgeEndpoint.class)).isEmpty();
      SagasEndpoint sagas = context.getBean(SagasEndpoint.class);
      assertThat(sagas.list(null, null, null, null, null, null).getBody().get("instances"))
          .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
          .hasSize(1);
    }
  }

  private static List<String> beansOfClassName(
      ConfigurableApplicationContext context, String className) {
    try {
      Class<?> type = Class.forName(className);
      return List.of(context.getBeanNamesForType(type));
    } catch (ClassNotFoundException absent) {
      return List.of();
    }
  }
}
