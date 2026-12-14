package io.github.gkosharovdev.sagaforge.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.spi.HandlingOutcome;
import io.github.gkosharovdev.sagaforge.core.spi.SagaHandlingResult;
import io.github.gkosharovdev.sagaforge.core.spi.SagaInstance;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.associations.ReopenFixture;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.associations.ReopenSaga;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.associations.ReopenScript;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code SagaContext.associateWith} in the runtime: contract rules C1, C2, C4 and C5 ({@code
 * specs/025-additional-associations} T011).
 */
class AssociateWithTest {

  private final ReopenFixture fixture = new ReopenFixture();

  @Test
  @DisplayName("a step's association commits with its unit of work and is logged once")
  void commitsWithStep() {
    String sagaId = fixture.request("b-1", "r-1").sagaId();

    assertThat(fixture.committed(sagaId).associations())
        .containsExactlyInAnyOrderEntriesOf(Map.of("bookingId", "b-1", "changeRequestId", "r-1"));
    assertThat(fixture.addedLogged()).containsExactly("changeRequestId=r-1");
    assertThat(fixture.logger().byEvent("saga.association.added").get(0).keys())
        .containsEntry("step", ReopenSaga.REQUESTED);
  }

  @Test
  @DisplayName("C1: associating the same value again is a no-op")
  void sameValueNoOp() {
    fixture.script().associateAgain("r-1");

    SagaHandlingResult result = fixture.request("b-1", "r-1");

    assertThat(result.outcome()).isEqualTo(HandlingOutcome.WAITING);
    assertThat(fixture.addedLogged()).containsExactly("changeRequestId=r-1");
  }

  @Test
  @DisplayName("C2: another value for the property fails the step like any step exception")
  void otherValueFailsStep() {
    fixture.script().associateAgain("r-2");

    SagaHandlingResult result = fixture.request("b-1", "r-1");

    assertThat(result.outcome()).isEqualTo(HandlingOutcome.FAILED);
    SagaInstance instance = fixture.committed(result.sagaId());
    assertThat(instance.status()).isEqualTo(SagaStatus.FAILED);
    assertThat(instance.failure().causeType()).isEqualTo(IllegalStateException.class.getName());
    assertThat(instance.failure().message())
        .contains("changeRequestId=r-1")
        .contains("changeRequestId=r-2");
  }

  @Test
  @DisplayName("C4: associateWith in a @SagaCompensation fails the compensation")
  void refusedInCompensation() {
    fixture.script().associateInCompensation();
    String sagaId = fixture.request("b-1", "r-1").sagaId();

    SagaHandlingResult result = ReopenFixture.only(fixture.rejected("b-1", "r-1"));

    assertThat(result.outcome()).isEqualTo(HandlingOutcome.COMPENSATION_FAILED);
    SagaInstance instance = fixture.committed(sagaId);
    assertThat(instance.steps().get(ReopenSaga.REQUESTED).compensation().failure().causeType())
        .isEqualTo(IllegalStateException.class.getName());
    assertThat(instance.associations()).doesNotContainKey("cancelId");
    assertThat(fixture.service().cancelled()).isEmpty();
  }

  @Test
  @DisplayName("C5: a rolled-back attempt's association is gone; the retry adds its own again")
  void rollbackDiscards() {
    fixture.script().associateOnce("extraId", "e-1").failStart(new ReopenScript.Flaky());

    SagaHandlingResult result = fixture.request("b-1", "r-1");

    assertThat(result.outcome()).isEqualTo(HandlingOutcome.WAITING);
    assertThat(fixture.pause().waits()).hasSize(1);
    assertThat(fixture.committed(result.sagaId()).associations())
        .containsExactlyInAnyOrderEntriesOf(Map.of("bookingId", "b-1", "changeRequestId", "r-1"));
    assertThat(fixture.addedLogged())
        .containsExactly("changeRequestId=r-1", "extraId=e-1", "changeRequestId=r-1");
  }
}
