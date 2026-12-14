package io.github.gkosharovdev.sagaforge.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.outcome.SagaCompleted;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingOutcome;
import io.github.gkosharovdev.sagaforge.core.spi.SagaHandlingResult;
import io.github.gkosharovdev.sagaforge.core.spi.SagaInstance;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.core.spi.StepStatus;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.associations.ReopenFixture;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.associations.ReopenSaga;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Routing on added associations: contract rules C7 to C10 and booking-service's stale-event
 * scenario ({@code specs/025-additional-associations} T012, T015).
 */
class AssociationRoutingTest {

  private final ReopenFixture fixture = new ReopenFixture();

  @Test
  @DisplayName("C7: an event on the added property continues the instance")
  void addedPropertyRoutes() {
    String sagaId = fixture.request("b-1", "r-1").sagaId();

    SagaHandlingResult done = ReopenFixture.only(fixture.done("b-1", "r-1"));

    assertThat(done.sagaId()).isEqualTo(sagaId);
    assertThat(done.outcome()).isEqualTo(HandlingOutcome.COMPLETED);
    assertThat(fixture.committed(sagaId).outcome()).isEqualTo(ReopenSaga.DONE);
  }

  @Test
  @DisplayName("C7: an event on the start property still continues the instance")
  void startPropertyStillRoutes() {
    String sagaId = fixture.request("b-1", "r-1").sagaId();

    SagaHandlingResult claim = ReopenFixture.only(fixture.claimReleased("b-1", "c-1"));

    assertThat(claim.sagaId()).isEqualTo(sagaId);
    assertThat(claim.outcome()).isEqualTo(HandlingOutcome.WAITING);
    assertThat(fixture.committed(sagaId).associations())
        .containsExactlyInAnyOrderEntriesOf(
            Map.of("bookingId", "b-1", "changeRequestId", "r-1", "claimId", "c-1"));
  }

  @Test
  @DisplayName("C7: a step correlates only on its own property, with no fallback")
  void noFallback() {
    fixture.request("b-1", "r-1");

    SagaHandlingResult other = ReopenFixture.only(fixture.done("b-1", "r-9"));

    assertThat(other.outcome()).isEqualTo(HandlingOutcome.UNMATCHED);
  }

  @Test
  @DisplayName("C8: an event the start unit of work recorded routes on the association it added")
  void inProcessEventSeesAddedAssociation() {
    String sagaId = fixture.request("b-1", "r-1").sagaId();

    SagaInstance instance = fixture.committed(sagaId);
    assertThat(instance.steps().get(ReopenSaga.PREPARED).status()).isEqualTo(StepStatus.COMPLETED);
  }

  @Test
  @DisplayName("C9: SagaCompleted carries every association")
  void outcomeCarriesAll() {
    fixture.request("b-1", "r-1");
    fixture.done("b-1", "r-1");

    assertThat(fixture.outbox().outcomes())
        .singleElement()
        .isInstanceOfSatisfying(
            SagaCompleted.class,
            completed ->
                assertThat(completed.associations())
                    .containsExactlyInAnyOrderEntriesOf(
                        Map.of("bookingId", "b-1", "changeRequestId", "r-1")));
  }

  @Test
  @DisplayName("C10: operations find an instance by an added association")
  void operationsFind() {
    String sagaId = fixture.request("b-1", "r-1").sagaId();

    assertThat(fixture.runtime().operations().findByAssociation("changeRequestId", "r-1"))
        .extracting(SagaInstance::sagaId)
        .containsExactly(sagaId);
  }

  @Nested
  @DisplayName("US2: a stale event leaves the current instance alone")
  class StaleEvent {

    @Test
    @DisplayName("request A completed, B running: A's late rejection touches only A")
    void afterCompletion() {
      String a = fixture.request("b-1", "A").sagaId();
      fixture.done("b-1", "A");
      String b = fixture.request("b-1", "B").sagaId();

      SagaHandlingResult late = ReopenFixture.only(fixture.rejected("b-1", "A"));

      assertThat(late.sagaId()).isEqualTo(a);
      assertThat(late.outcome()).isIn(HandlingOutcome.DUPLICATE, HandlingOutcome.UNEXPECTED);
      assertUntouched(b);
    }

    @Test
    @DisplayName("request A compensated, B running: A's repeated rejection touches only A")
    void afterCompensation() {
      String a = fixture.request("b-1", "A").sagaId();
      fixture.rejected("b-1", "A");
      assertThat(fixture.committed(a).status()).isEqualTo(SagaStatus.COMPENSATED);
      String b = fixture.request("b-1", "B").sagaId();

      SagaHandlingResult late = ReopenFixture.only(fixture.rejected("b-1", "A"));

      assertThat(late.sagaId()).isEqualTo(a);
      assertThat(late.outcome()).isIn(HandlingOutcome.DUPLICATE, HandlingOutcome.UNEXPECTED);
      assertUntouched(b);
      assertThat(fixture.service().cancelled()).containsExactly("A");
    }

    @Test
    @DisplayName("no instance for request A at all: UNMATCHED")
    void noInstance() {
      String b = fixture.request("b-1", "B").sagaId();

      SagaHandlingResult late = ReopenFixture.only(fixture.rejected("b-1", "A"));

      assertThat(late.outcome()).isEqualTo(HandlingOutcome.UNMATCHED);
      assertUntouched(b);
    }

    private void assertUntouched(String sagaId) {
      SagaInstance instance = fixture.committed(sagaId);
      assertThat(instance.status()).isEqualTo(SagaStatus.RUNNING);
      assertThat(instance.compensationTrigger()).isNull();
      assertThat(instance.steps().get(ReopenSaga.REJECTED).status())
          .isNotEqualTo(StepStatus.COMPLETED);
    }
  }
}
