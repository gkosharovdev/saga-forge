package io.github.gkosharovdev.sagaforge.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.annotation.EndSaga;
import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaCompensation;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaId;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaStep;
import io.github.gkosharovdev.sagaforge.core.annotation.StartCompensation;
import io.github.gkosharovdev.sagaforge.core.annotation.StartSaga;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingOutcome;
import io.github.gkosharovdev.sagaforge.test.fixtures.Shop.OrderPlaced;
import io.github.gkosharovdev.sagaforge.test.fixtures.Shop.PaymentTaken;
import io.github.gkosharovdev.sagaforge.test.fixtures.Shop.StockMissing;
import io.github.gkosharovdev.sagaforge.test.fixtures.Shop.StockReserved;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code expectCompensations} names compensation methods also for a saga whose stored type is a
 * declared {@code @Saga(name)} that is no class name any more, as after a move (booking-service
 * D8).
 */
class NamedSagaCompensationsTest {

  /** Stored under a class name that no longer exists, as a moved saga keeps its old name. */
  @Saga(name = "legacy.support.ReopenSaga")
  public static final class MovedSaga {

    @SagaId private String sagaId;

    @StartSaga
    @SagaStep(associationProperty = "orderId")
    public void placed(OrderPlaced event) {
      // Starts the instance.
    }

    @SagaStep(associationProperty = "orderId")
    public void paymentTaken(PaymentTaken event) {
      // Something to undo.
    }

    @EndSaga
    @SagaStep(associationProperty = "orderId")
    public void stockReserved(StockReserved event) {
      // Terminal step.
    }

    @StartCompensation
    @SagaStep(associationProperty = "orderId")
    public void stockMissing(StockMissing event) {
      // The business failure.
    }

    @SagaCompensation(forStep = "paymentTaken")
    public void refuseRequest() {
      // Undoes paymentTaken.
    }

    @SagaCompensation(forStep = "placed")
    public void releaseClaim() {
      // Undoes placed.
    }
  }

  @Test
  @DisplayName("compensations of a named saga are reported by method name")
  void methodNames() {
    SagaFixture fixture = SagaFixture.of(MovedSaga.class).build();
    fixture.given(new OrderPlaced("o-1", "10"), new PaymentTaken("p-1", "o-1", "10"));

    Then then =
        fixture
            .when(new StockMissing("o-1"))
            .expectOutcome(HandlingOutcome.COMPENSATED)
            .expectCompensations("refuseRequest", "releaseClaim");

    assertThat(fixture.instance(MovedSaga.class, "o-1").sagaType())
        .isEqualTo("legacy.support.ReopenSaga");
    assertThatThrownBy(() -> then.expectCompensations("paymentTaken", "placed"))
        .isInstanceOf(SagaExpectationError.class)
        .hasMessageContaining("[refuseRequest, releaseClaim]");
  }
}
