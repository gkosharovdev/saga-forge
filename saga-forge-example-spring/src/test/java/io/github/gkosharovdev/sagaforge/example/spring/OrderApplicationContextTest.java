package io.github.gkosharovdev.sagaforge.example.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.outcome.SagaCompensated;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.spring.test.SagaForgeTestMode;
import io.github.gkosharovdev.sagaforge.test.SagaExpectationError;
import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import java.math.BigDecimal;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.annotation.Transactional;

/**
 * The Spring example as a context test without a database ({@code specs/020-spring-context-tests}
 * quickstart §1, §2 and §4; SC-001, SC-002, FR-021): the same three scenarios as {@link
 * OrderApplicationContainerTest}, with Saga Forge's test mode in place of Postgres and the
 * in-memory transport, and {@link OrderRepository} as a Spring Data map repository. Every call
 * returns with the saga done, so there is no wait.
 *
 * <p>The tests share one context and do not reset Saga Forge's state between them: a reset starts
 * saga ids, and so command ids, at {@code saga-1} again, and {@link PaymentProvider}, which keeps
 * its payments by idempotency key, would take a new order's charge for an earlier one's. Each test
 * uses its own order ids instead.
 */
class OrderApplicationContextTest {

  /** The JDBC data source, its transactions and SQL initialisation, and Spring Data JDBC. */
  static final String NO_DATABASE =
      "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
          + "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration,"
          + "org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration,"
          + "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration,"
          + "org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration,"
          + "org.springframework.boot.data.jdbc.autoconfigure.DataJdbcRepositoriesAutoConfiguration";

  private static ConfigurableApplicationContext context;
  private static SagaFixture sagas;
  private static long startedAt;

  /** A test-only service that places an order and then fails (quickstart §2). */
  // a plain source, not a @Configuration, so the application's component scan leaves it out
  static class FailingPlacementConfiguration {

    @Bean
    FailingPlacement failingPlacement(OrderPlacement placement) {
      return new FailingPlacement(placement);
    }
  }

  static class FailingPlacement {

    private final OrderPlacement placement;

    FailingPlacement(OrderPlacement placement) {
      this.placement = placement;
    }

    @Transactional
    public void placeAndFail(String orderId) {
      placement.place(orderId, new BigDecimal("5.00"), true);
      throw new IllegalStateException("the caller gives up on " + orderId);
    }
  }

  @BeforeAll
  static void start() {
    context =
        new SpringApplicationBuilder(
                OrderApplication.class,
                MapRepositoriesConfiguration.class,
                FailingPlacementConfiguration.class)
            .initializers(SagaForgeTestMode.initializer())
            .web(WebApplicationType.NONE)
            .properties("spring.autoconfigure.exclude=" + NO_DATABASE)
            .run();
    sagas = SagaForgeTestMode.fixture(context);
    startedAt = System.nanoTime();
  }

  @AfterAll
  static void stop() {
    if (context != null) {
      context.close();
    }
  }

  @Test
  @DisplayName("the three scenarios of the container test, with no wait, in under 2 seconds")
  void scenarios() {
    long begin = System.nanoTime();
    OrderPlacement placement = context.getBean(OrderPlacement.class);
    PaymentProvider payments = context.getBean(PaymentProvider.class);
    OrderRepository orders = context.getBean(OrderRepository.class);
    FailedOrders failed = context.getBean(FailedOrders.class);

    placement.place("order-1", new BigDecimal("42.00"), true);
    assertThat(sagas.instance(OrderProcessingSaga.class, "order-1").status())
        .isEqualTo(SagaStatus.COMPLETED);
    assertThat(orders.findById("order-1").orElseThrow().status()).isEqualTo(Order.Status.COMPLETED);
    assertThat(payments.charges()).containsValue(new BigDecimal("42.00"));

    placement.place("order-2", new BigDecimal("9.99"), false);
    assertThat(sagas.instance(OrderProcessingSaga.class, "order-2").status())
        .isEqualTo(SagaStatus.COMPENSATED);
    assertThat(orders.findById("order-2").orElseThrow().status())
        .isEqualTo(Order.Status.OUT_OF_STOCK);
    assertThat(payments.refunds()).containsValue(new BigDecimal("9.99"));
    assertThat(failed.orderIds()).doesNotContain("order-2");

    placement.place("order-3", new BigDecimal("-1.00"), true);
    assertThat(sagas.instance(OrderProcessingSaga.class, "order-3").status())
        .isEqualTo(SagaStatus.FAILED);
    assertThat(failed.orderIds()).containsOnlyOnce("order-3");

    assertThat(Duration.ofNanos(System.nanoTime() - begin)).isLessThan(Duration.ofSeconds(2));
    assertThat(begin).isGreaterThanOrEqualTo(startedAt);
  }

  @Test
  @DisplayName("a rolled-back placement starts no saga")
  void rollbackDropsTheStart() {
    assertThatThrownBy(() -> context.getBean(FailingPlacement.class).placeAndFail("order-4"))
        .hasMessage("the caller gives up on order-4");

    assertThatThrownBy(() -> sagas.instance(OrderProcessingSaga.class, "order-4"))
        .isInstanceOf(SagaExpectationError.class)
        .hasMessageContaining("OrderProcessingSaga")
        .hasMessageContaining("order-4");
  }

  @Test
  @DisplayName("expectations through the fixture: a stock shortage is compensated")
  void expectationsThroughTheFixture() {
    OrderPlacement placement = context.getBean(OrderPlacement.class);

    sagas
        .whenInvoking(() -> placement.place("order-5", new BigDecimal("9.99"), false))
        .instance(OrderProcessingSaga.class, "order-5")
        .expectStatus(SagaStatus.COMPENSATED)
        .expectCompensations("compensatePayment")
        .expectOutcomeEvent(SagaCompensated.class);
  }
}
