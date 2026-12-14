package io.github.gkosharovdev.sagaforge.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.outcome.SagaCompleted;
import io.github.gkosharovdev.sagaforge.core.outcome.SagaFailed;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingOutcome;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.test.fixtures.Reopen.CancelReopen;
import io.github.gkosharovdev.sagaforge.test.fixtures.Reopen.ReopenDone;
import io.github.gkosharovdev.sagaforge.test.fixtures.Reopen.ReopenRefused;
import io.github.gkosharovdev.sagaforge.test.fixtures.Reopen.ReopenRejected;
import io.github.gkosharovdev.sagaforge.test.fixtures.Reopen.ReopenRequested;
import io.github.gkosharovdev.sagaforge.test.fixtures.Reopen.ReopenSaga;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Additional associations in the fixture: quickstart checks 1 to 4 and {@code expectAssociation}
 * ({@code specs/025-additional-associations} T020, contract C12).
 */
class AssociationsFixtureTest {

  private final SagaFixture fixture = SagaFixture.of(ReopenSaga.class).build();

  @Test
  @DisplayName("1: a stale rejection for request A leaves request B's instance alone")
  void staleEvent() {
    fixture.given(
        new ReopenRequested("b-1", "A"),
        new ReopenDone("b-1", "A"),
        new ReopenRequested("b-1", "B"));

    Then then = fixture.when(new ReopenRejected("b-1", "A"));

    assertThat(then.result().results().get(0).outcome())
        .isIn(HandlingOutcome.DUPLICATE, HandlingOutcome.UNEXPECTED);
    assertThat(fixture.instance(ReopenSaga.class, "B").status()).isEqualTo(SagaStatus.RUNNING);
    then.expectNoCommands().expectNoOutcomeEvent();
  }

  @Test
  @DisplayName("1: with no instance for request A at all, the rejection is UNMATCHED")
  void staleEventWithoutInstance() {
    fixture.given(new ReopenRequested("b-1", "B"));

    fixture.when(new ReopenRejected("b-1", "A")).expectOutcome(HandlingOutcome.UNMATCHED);
  }

  @Test
  @DisplayName("2: the second key routes, and SagaCompleted carries both associations")
  void secondKeyRoutes() {
    fixture.given(new ReopenRequested("b-1", "B"));

    Then then =
        fixture
            .when(new ReopenDone("b-1", "B"))
            .expectStatus(SagaStatus.COMPLETED)
            .expectAssociation("bookingId", "b-1")
            .expectAssociation("changeRequestId", "B")
            .expectOutcomeEvent(SagaCompleted.class);

    assertThat(then.result().outcomeEvents())
        .singleElement()
        .satisfies(
            outcome ->
                assertThat(outcome.associations())
                    .containsExactlyInAnyOrderEntriesOf(
                        Map.of("bookingId", "b-1", "changeRequestId", "B")));
  }

  @Test
  @DisplayName("3: a failed start keeps the change request, and SagaFailed carries it")
  void failedStartKeepsKey() {
    Then then =
        fixture
            .when(new ReopenRequested("b-1", "A", null, true))
            .expectStatus(SagaStatus.FAILED)
            .expectFailure(ReopenRefused.class, FailureClassification.FINAL)
            .expectAssociation("changeRequestId", "A")
            .expectOutcomeEvent(SagaFailed.class);

    assertThat(then.result().outcomeEvents())
        .singleElement()
        .satisfies(
            outcome -> assertThat(outcome.associations()).containsEntry("changeRequestId", "A"));
    assertThat(fixture.instance(ReopenSaga.class, "A").associations())
        .containsEntry("bookingId", "b-1");
  }

  @Test
  @DisplayName("4: another value for the property fails the step with IllegalStateException")
  void oneValuePerProperty() {
    fixture
        .when(new ReopenRequested("b-1", "A", "other", false))
        .expectStatus(SagaStatus.FAILED)
        .expectFailure(IllegalStateException.class, FailureClassification.UNCLASSIFIED)
        .expectAssociation("changeRequestId", "A");
  }

  @Test
  @DisplayName("a rejection on the second key compensates the start step")
  void rejectionCompensates() {
    fixture.given(new ReopenRequested("b-1", "A"));

    fixture
        .when(new ReopenRejected("b-1", "A"))
        .expectStatus(SagaStatus.COMPENSATED)
        .expectCompensations("cancelReopen")
        .expectCommands(new CancelReopen("b-1", "A"));
  }

  @Test
  @DisplayName("expectAssociation names the expected association and the actual ones, sorted")
  void expectAssociationFailureText() {
    Then then = fixture.when(new ReopenRequested("b-1", "A"));

    assertThatThrownBy(() -> then.expectAssociation("changeRequestId", "B"))
        .isInstanceOf(SagaExpectationError.class)
        .hasMessageContaining("expected association: changeRequestId=B")
        .hasMessageContaining("associations:")
        .hasMessageContaining("{bookingId=b-1, changeRequestId=A}");
  }
}
