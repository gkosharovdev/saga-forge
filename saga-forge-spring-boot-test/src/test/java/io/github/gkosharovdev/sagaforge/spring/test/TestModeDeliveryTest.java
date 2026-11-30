package io.github.gkosharovdev.sagaforge.spring.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.event.EventPublisher;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.spring.test.app.loop.LoopTestApp;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.OrderSaga;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.OrderService;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.Payments;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.Receipts;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.SendReceipt;
import io.github.gkosharovdev.sagaforge.test.SagaExpectationError;
import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * {@code specs/020-spring-context-tests} T020: synchronous delivery after the application's
 * transaction commits (FR-008, FR-012, FR-013, US1).
 */
class TestModeDeliveryTest {

  private static ConfigurableApplicationContext context;
  private static SagaFixture sagas;
  private static OrderService orders;

  @BeforeAll
  static void start() {
    context = TestApps.run(OrderTestApp.class);
    sagas = SagaForgeTestMode.fixture(context);
    orders = context.getBean(OrderService.class);
  }

  @AfterAll
  static void stop() {
    context.close();
  }

  @BeforeEach
  void reset() {
    sagas.reset();
  }

  @Test
  @DisplayName("a start published in a transaction has run the saga when the call returns")
  void deliveredAfterCommit() {
    orders.place("o-1");

    assertThat(context.getBean(Payments.class).charged()).contains("o-1");
    assertThat(sagas.instance(OrderSaga.class, "o-1").status()).isEqualTo(SagaStatus.COMPLETED);
  }

  @Test
  @DisplayName("a rolled-back transaction leaves no saga instance")
  void rollbackLeavesNothing() {
    assertThatThrownBy(() -> orders.placeAndFail("o-2")).isInstanceOf(IllegalStateException.class);

    assertThatThrownBy(() -> sagas.instance(OrderSaga.class, "o-2"))
        .isInstanceOf(SagaExpectationError.class);
    assertThat(context.getBean(Payments.class).charged()).doesNotContain("o-2");
  }

  @Test
  @DisplayName("a start published outside any transaction is delivered at once")
  void outsideTransaction() {
    orders.placeWithoutTransaction("o-3");

    assertThat(sagas.instance(OrderSaga.class, "o-3").status()).isEqualTo(SagaStatus.COMPLETED);
  }

  @Test
  @DisplayName("an outbox command sent in a transaction is handled only after the commit")
  void outboxCommandAfterCommit() {
    Receipts receipts = context.getBean(Receipts.class);
    receipts.failNext(0, false);

    orders.sendReceipt("o-4", () -> assertThat(receipts.sent()).doesNotContain("o-4"));

    assertThat(receipts.sent()).contains("o-4");
  }

  @Test
  @DisplayName("a unit of work during delivery runs in a transaction of its own")
  void deliveryInNewTransaction() {
    Payments payments = context.getBean(Payments.class);
    int before = payments.transactionNames().size();

    orders.place("o-5");

    assertThat(payments.transactionNames().subList(before, payments.transactionNames().size()))
        .containsExactly("saga-forge");
  }

  @Test
  @DisplayName("an exception of an application listener reaches the caller")
  void listenerExceptionReachesCaller() {
    assertThatThrownBy(() -> orders.place("refused-1"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("vetting refused");
  }

  @Test
  @DisplayName("a transient outbox failure is retried; FINAL gives up after one attempt")
  void outboxRetries() {
    Receipts receipts = context.getBean(Receipts.class);
    receipts.failNext(2, false);

    sagas.whenInvoking(() -> orders.sendReceipt("o-6", () -> {})).expectNoCommandSetAside();
    assertThat(receipts.attempts()).isEqualTo(3);
    assertThat(receipts.sent()).contains("o-6");

    receipts.failNext(5, true);
    sagas
        .whenInvoking(() -> orders.sendReceipt("o-7", () -> {}))
        .expectCommandSetAside(SendReceipt.class, FailureClassification.FINAL);
    assertThat(receipts.attempts()).isEqualTo(1);
  }

  @Test
  @DisplayName("saga-forge.transport.max-attempts bounds the attempts of an outbox command")
  void maxAttemptsProperty() {
    try (ConfigurableApplicationContext limited =
        TestApps.run(OrderTestApp.class, "saga-forge.transport.max-attempts=2")) {
      Receipts receipts = limited.getBean(Receipts.class);
      receipts.failNext(5, false);

      SagaForgeTestMode.fixture(limited)
          .whenInvoking(() -> limited.getBean(OrderService.class).sendReceipt("o-8", () -> {}))
          .expectCommandSetAside(SendReceipt.class, FailureClassification.EXHAUSTED);
      assertThat(receipts.attempts()).isEqualTo(2);
    }
  }

  @Test
  @DisplayName("sagas that keep triggering each other fail the call after the bound")
  void boundedDelivery() {
    try (ConfigurableApplicationContext loop = TestApps.run(LoopTestApp.class)) {
      EventPublisher publisher = loop.getBean(EventPublisher.class);

      assertThatThrownBy(() -> publisher.publish(new LoopTestApp.Ping("b")))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("more than 10000")
          .hasMessageContaining("last: ");
    }
  }
}
