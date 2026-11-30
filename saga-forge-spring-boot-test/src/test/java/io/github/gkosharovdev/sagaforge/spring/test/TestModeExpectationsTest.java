package io.github.gkosharovdev.sagaforge.spring.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.metadata.SagaMetadata;
import io.github.gkosharovdev.sagaforge.core.operations.SagaInstanceQuery;
import io.github.gkosharovdev.sagaforge.core.outcome.SagaCompleted;
import io.github.gkosharovdev.sagaforge.core.spi.SagaInstance;
import io.github.gkosharovdev.sagaforge.core.spi.SagaLifecycleEventKind;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.ChargeCard;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.OrderSaga;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.OrderService;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.Receipts;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.SendReceipt;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.ShopOrder;
import io.github.gkosharovdev.sagaforge.test.SagaExpectationError;
import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * {@code specs/020-spring-context-tests} T029 (FR-017 to FR-019): the fixture's expectations in a
 * context test.
 *
 * <p>FR-018 asks that a lookup finding more than one instance fail. A start event for an id that
 * already has an instance of the saga type starts no second one, so the case does not arise for one
 * saga type; the test view keeps the fixture's rule, the most recently created instance (memory.md
 * G-020-11).
 */
class TestModeExpectationsTest {

  private static ConfigurableApplicationContext context;
  private static SagaFixture sagas;
  private static OrderService orders;

  @BeforeAll
  static void start() {
    context = TestApps.run(OrderTestApp.class, "saga-forge.metadata.mdc-keys=correlationId");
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
  @DisplayName("the fixture's expectations pass on what the action did")
  void expectations() {
    MDC.put("correlationId", "c-1");
    try {
      sagas
          .whenInvoking(() -> orders.place("e-1"))
          .instance(OrderSaga.class, "e-1")
          .expectStatus(SagaStatus.COMPLETED)
          .expectCompletedStep("placed")
          .expectCompletedStep("charged")
          .expectCommands(new ChargeCard("e-1"))
          .expectContext("orderId", "e-1")
          .expectOutcomeEvent(SagaCompleted.class)
          .expectHistory(
              SagaLifecycleEventKind.CREATED,
              SagaLifecycleEventKind.STEP_COMPLETED,
              SagaLifecycleEventKind.COMPLETED)
          .expectMetadata(SagaMetadata.of(Map.of("correlationId", "c-1")))
          .expectNoCommandSetAside();
    } finally {
      MDC.remove("correlationId");
    }
  }

  @Test
  @DisplayName("a wrong expectation throws in the fixture's style")
  void wrongExpectation() {
    assertThatThrownBy(
            () ->
                sagas
                    .whenInvoking(() -> orders.place("e-2"))
                    .instance(OrderSaga.class, "e-2")
                    .expectStatus(SagaStatus.FAILED))
        .isInstanceOf(SagaExpectationError.class)
        .hasMessageContaining("OrderSaga[orderId=e-2]")
        .hasMessageContaining("when an invoked action")
        .hasMessageContaining("expected status: FAILED")
        .hasMessageContaining("actual:          COMPLETED");
  }

  @Test
  @DisplayName("a missing instance names the saga type and the association value")
  void missingInstance() {
    assertThatThrownBy(() -> sagas.instance(OrderSaga.class, "nowhere"))
        .isInstanceOf(SagaExpectationError.class)
        .hasMessageContaining("No OrderSaga instance is associated with 'nowhere'");
    assertThatThrownBy(
            () -> sagas.whenInvoking(() -> {}).instance(OrderSaga.class, "nowhere").expectStarted())
        .isInstanceOf(SagaExpectationError.class)
        .hasMessageContaining("OrderSaga")
        .hasMessageContaining("nowhere");
  }

  @Test
  @DisplayName("more than one instance for one id fails the lookup, naming type and id")
  void startedTwice() {
    orders.place("e-3");
    orders.place("e-3");

    assertThat(sagas.operations().findByAssociation("orderId", "e-3")).hasSize(2);
    assertThatThrownBy(() -> sagas.instance(OrderSaga.class, "e-3"))
        .isInstanceOf(SagaExpectationError.class)
        .hasMessageContaining("2 OrderSaga instances are associated with 'e-3'")
        .hasMessageContaining("[saga-1, saga-2]");
  }

  @Test
  @DisplayName("operations see the same instances as the test view")
  void operationsSeeTheSameInstances() {
    orders.place("e-4");
    orders.place("e-5");

    assertThat(
            sagas
                .operations()
                .list(SagaInstanceQuery.all().withSagaTypes(OrderSaga.class.getName()))
                .instances()
                .stream()
                .map(SagaInstance::sagaId))
        .containsExactlyInAnyOrder(
            sagas.instance(OrderSaga.class, "e-4").sagaId(),
            sagas.instance(OrderSaga.class, "e-5").sagaId());
  }

  @Test
  @DisplayName("methods the context owns throw, naming the Spring alternative")
  void attachedModeMethods() {
    assertThatThrownBy(() -> sagas.aggregate(ShopOrder.class, "e-6"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("not available in a Spring context test: aggregate(...)")
        .hasMessageContaining("repository");
    assertThatThrownBy(() -> sagas.givenAggregates(new ShopOrder()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("not available in a Spring context test");
  }

  @Test
  @DisplayName("an outbox command outside a saga given up for good is seen as set aside")
  void commandSetAside() {
    context.getBean(Receipts.class).failNext(1, true);

    sagas
        .whenInvoking(() -> orders.sendReceipt("e-7", () -> {}))
        .expectCommandSetAside(SendReceipt.class, FailureClassification.FINAL);
  }
}
