package io.github.gkosharovdev.sagaforge.core.failure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@link FailureVerdict} and {@link ClassifiedFailure} invariants (022 data-model). */
class FailureVerdictTest {

  @Test
  @DisplayName("a verdict is FINAL or TRANSIENT with a deciding type")
  void verdict() {
    assertThat(FailureVerdict.finalBy(IllegalStateException.class).classification())
        .isEqualTo(FailureClassification.FINAL);
    assertThat(FailureVerdict.transientBy(IllegalStateException.class).classification())
        .isEqualTo(FailureClassification.TRANSIENT);
    assertThatThrownBy(
            () -> new FailureVerdict(FailureClassification.EXHAUSTED, IllegalStateException.class))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new FailureVerdict(FailureClassification.UNCLASSIFIED, IllegalStateException.class))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> FailureVerdict.finalBy(null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("a classified failure's source matches its classification and decider")
  void classifiedFailure() {
    FailureCauses decided = new FailureCauses(List.of("a.B"), false, "a.B");
    FailureCauses undecided = FailureCauses.unknown("a.B");

    assertThatThrownBy(
            () ->
                new ClassifiedFailure(
                    FailureClassification.EXHAUSTED, ClassificationSource.MARKER, decided))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new ClassifiedFailure(
                    FailureClassification.FINAL, ClassificationSource.NONE, undecided))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new ClassifiedFailure(
                    FailureClassification.FINAL, ClassificationSource.MARKER, undecided))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(
            new ClassifiedFailure(
                    FailureClassification.UNCLASSIFIED, ClassificationSource.NONE, undecided)
                .source())
        .isEqualTo(ClassificationSource.NONE);
  }
}
