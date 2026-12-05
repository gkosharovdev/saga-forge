package io.github.gkosharovdev.sagaforge.core.failure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@link ExceptionTypeClassifier} (022 contracts/failure-classification.md C5). */
class ExceptionTypeClassifierTest {

  static class DomainRejection extends RuntimeException {
    DomainRejection() {}

    DomainRejection(Throwable cause) {
      super(cause);
    }
  }

  static final class InsufficientCredit extends DomainRejection {}

  static final class Busy extends RuntimeException {
    Busy(Throwable cause) {
      super(cause);
    }
  }

  @Test
  @DisplayName("a subclass of a final type wrapped in another exception is final, decided by it")
  void finalSubclassInChain() {
    ExceptionTypeClassifier classifier =
        ExceptionTypeClassifier.builder().finalOn(DomainRejection.class).build();

    FailureVerdict verdict =
        classifier.classify(new IllegalStateException("w", new InsufficientCredit())).orElseThrow();

    assertThat(verdict.classification()).isEqualTo(FailureClassification.FINAL);
    assertThat(verdict.decidingType()).isEqualTo(InsufficientCredit.class);
  }

  @Test
  @DisplayName("the outermost listed element wins")
  void outermostWins() {
    ExceptionTypeClassifier classifier =
        ExceptionTypeClassifier.builder()
            .finalOn(DomainRejection.class)
            .transientOn(Busy.class)
            .build();

    FailureVerdict verdict = classifier.classify(new Busy(new DomainRejection())).orElseThrow();

    assertThat(verdict.classification()).isEqualTo(FailureClassification.TRANSIENT);
    assertThat(verdict.decidingType()).isEqualTo(Busy.class);
  }

  @Test
  @DisplayName("an element matching a final and a transient type is final")
  void finalWinsAtOneElement() {
    ExceptionTypeClassifier classifier =
        ExceptionTypeClassifier.builder()
            .transientOn(RuntimeException.class)
            .finalOn(DomainRejection.class)
            .build();

    assertThat(classifier.classify(new DomainRejection()).orElseThrow().classification())
        .isEqualTo(FailureClassification.FINAL);
  }

  @Test
  @DisplayName("an unlisted failure has no verdict")
  void unlisted() {
    ExceptionTypeClassifier classifier =
        ExceptionTypeClassifier.builder().finalOn(DomainRejection.class).build();

    assertThat(classifier.classify(new IllegalStateException())).isEmpty();
  }

  @Test
  @DisplayName("Error types, null and a type in both lists are rejected")
  @SuppressWarnings("unchecked")
  void validation() {
    assertThatThrownBy(() -> ExceptionTypeClassifier.builder().finalOn(AssertionError.class))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Error");
    assertThatThrownBy(
            () -> ExceptionTypeClassifier.builder().finalOn((Class<? extends Throwable>) null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                ExceptionTypeClassifier.builder()
                    .finalOn(DomainRejection.class)
                    .transientOn(List.of(DomainRejection.class))
                    .build())
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(DomainRejection.class.getName());
  }

  @Test
  @DisplayName("toString lists the types")
  void describes() {
    assertThat(ExceptionTypeClassifier.builder().finalOn(DomainRejection.class).build().toString())
        .contains("final=[" + DomainRejection.class.getName() + "]");
  }
}
