package io.github.gkosharovdev.sagaforge.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.failure.ExceptionTypeClassifier;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifiers;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingOutcome;
import io.github.gkosharovdev.sagaforge.core.spi.SagaFailure;
import io.github.gkosharovdev.sagaforge.core.spi.SagaHandlingResult;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.retry.CourierRejected;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.retry.RecordingPause;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.retry.RetryFixture;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.retry.RetrySaga;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * A step's failed attempt is classified by the engine's classifiers before the markers and the
 * step's {@code retryOn} types (specs/022-outbox-failure-policy US1 scenarios 3 and 4, C1).
 */
class StepClassificationTest {

  private static final String BOOKING = "booking-1";

  /** An unmarked domain rejection, as a jMolecules-only domain throws it. */
  static final class CourierUnavailable extends RuntimeException {
    CourierUnavailable(String message) {
      super(message);
    }
  }

  private final RetryFixture fixture = new RetryFixture();
  private final RecordingPause pause = new RecordingPause();

  private SagaRuntime engine(ExceptionTypeClassifier classifier) {
    return fixture.engine(pause, FailureClassifiers.of(List.of(classifier)));
  }

  @Test
  @DisplayName("a classifier calling an unmarked failure TRANSIENT retries it within @RetryPolicy")
  void transientByClassifier() {
    SagaRuntime engine =
        engine(ExceptionTypeClassifier.builder().transientOn(CourierUnavailable.class).build());
    fixture.script().thenFail(2, () -> new CourierUnavailable("busy"));

    SagaHandlingResult result = RetryFixture.book(engine, BOOKING, 100);

    assertThat(result.outcome()).isEqualTo(HandlingOutcome.COMPLETED);
    assertThat(fixture.script().calls()).isEqualTo(3);
    assertThat(pause.waits()).hasSize(2);
  }

  @Test
  @DisplayName(
      "a classifier calling a wrapped unmarked failure FINAL ends retrying at once, with the chain")
  void finalByClassifier() {
    SagaRuntime engine =
        engine(ExceptionTypeClassifier.builder().finalOn(CourierUnavailable.class).build());
    fixture
        .script()
        .thenFail(1, () -> new IllegalStateException("proxy", new CourierUnavailable("none")));

    SagaHandlingResult result = RetryFixture.book(engine, BOOKING, 100);

    assertThat(result.outcome()).isEqualTo(HandlingOutcome.FAILED);
    SagaFailure failure = result.failure();
    assertThat(failure.classification()).isEqualTo(FailureClassification.FINAL);
    assertThat(failure.attempts()).isEqualTo(1);
    assertThat(failure.stepName()).isEqualTo(RetrySaga.CHARGED_STEP);
    assertThat(failure.causeType()).isEqualTo(IllegalStateException.class.getName());
    assertThat(failure.causes().types())
        .containsExactly(IllegalStateException.class.getName(), CourierUnavailable.class.getName());
    assertThat(failure.causes().decidingType()).isEqualTo(CourierUnavailable.class.getName());
    assertThat(fixture.committed(result.sagaId()).failure()).isEqualTo(failure);
    assertThat(fixture.script().calls()).isEqualTo(1);
    assertThat(pause.waits()).isEmpty();
    assertThat(fixture.logger().byEvent("saga.instance.failed"))
        .singleElement()
        .satisfies(
            logged ->
                assertThat(logged.keys())
                    .containsEntry("decidedBy", CourierUnavailable.class.getName()));
  }

  @Test
  @DisplayName("a classifier contradicting a FinalFailure marker wins")
  void classifierOverridesMarker() {
    SagaRuntime engine =
        engine(ExceptionTypeClassifier.builder().transientOn(CourierRejected.class).build());
    fixture.script().thenFail(1, () -> new CourierRejected("rejected once"));

    SagaHandlingResult result = RetryFixture.book(engine, BOOKING, 100);

    assertThat(result.outcome()).isEqualTo(HandlingOutcome.COMPLETED);
    assertThat(fixture.script().calls()).isEqualTo(2);
  }

  @Test
  @DisplayName("a TRANSIENT verdict on every attempt ends EXHAUSTED, keeping the decider")
  void exhaustedKeepsCauses() {
    SagaRuntime engine =
        engine(ExceptionTypeClassifier.builder().transientOn(CourierUnavailable.class).build());
    fixture.script().thenFail(3, () -> new CourierUnavailable("busy"));

    SagaFailure failure = RetryFixture.book(engine, BOOKING, 100).failure();

    assertThat(failure.classification()).isEqualTo(FailureClassification.EXHAUSTED);
    assertThat(failure.attempts()).isEqualTo(3);
    assertThat(failure.causes().decidingType()).isEqualTo(CourierUnavailable.class.getName());
  }

  @Test
  @DisplayName("without classifiers an unmarked failure is still UNCLASSIFIED (parity)")
  void noClassifiers() {
    SagaRuntime engine = fixture.engine(pause);
    fixture.script().thenFail(1, () -> new CourierUnavailable("none"));

    SagaFailure failure = RetryFixture.book(engine, BOOKING, 100).failure();

    assertThat(failure.classification()).isEqualTo(FailureClassification.UNCLASSIFIED);
    assertThat(failure.causes().decidingType()).isNull();
  }
}
