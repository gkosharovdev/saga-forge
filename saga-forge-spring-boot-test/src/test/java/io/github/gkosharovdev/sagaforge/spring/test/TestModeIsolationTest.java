package io.github.gkosharovdev.sagaforge.spring.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.OrderSaga;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.OrderService;
import io.github.gkosharovdev.sagaforge.test.SagaExpectationError;
import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * {@code specs/020-spring-context-tests} T036 (FR-016, SC-005): contexts in one JVM keep their own
 * Saga Forge state, and a reset lets a test start over.
 *
 * <p>The module's suite gives the same results in either order; to check, run it twice:
 *
 * <pre>
 * mvn -pl saga-forge-spring-boot-test test -Dsurefire.runOrder=alphabetical
 * mvn -pl saga-forge-spring-boot-test test -Dsurefire.runOrder=reversealphabetical
 * </pre>
 */
class TestModeIsolationTest {

  @Test
  @DisplayName("two contexts in one JVM share no instances")
  void contextsAreIsolated() {
    try (ConfigurableApplicationContext first = TestApps.run(OrderTestApp.class);
        ConfigurableApplicationContext second = TestApps.run(OrderTestApp.class)) {
      first.getBean(OrderService.class).place("i-1");

      assertThat(SagaForgeTestMode.fixture(first).instance(OrderSaga.class, "i-1").status())
          .isEqualTo(SagaStatus.COMPLETED);
      assertThatThrownBy(() -> SagaForgeTestMode.fixture(second).instance(OrderSaga.class, "i-1"))
          .isInstanceOf(SagaExpectationError.class);
      assertThat(SagaForgeTestMode.fixture(second).operations().findByAssociation("orderId", "i-1"))
          .isEmpty();
    }
  }

  @Test
  @DisplayName("a reset mid-test lets a used association start again, from saga-1")
  void resetMidTest() {
    try (ConfigurableApplicationContext context = TestApps.run(OrderTestApp.class)) {
      SagaFixture sagas = SagaForgeTestMode.fixture(context);
      OrderService orders = context.getBean(OrderService.class);
      orders.place("i-2");
      orders.place("i-3");

      sagas.reset();
      orders.place("i-3");

      assertThat(sagas.operations().findByAssociation("orderId", "i-2")).isEmpty();
      assertThat(sagas.instance(OrderSaga.class, "i-3").sagaId()).isEqualTo("saga-1");
      assertThat(sagas.instance(OrderSaga.class, "i-3").status()).isEqualTo(SagaStatus.COMPLETED);
    }
  }
}
