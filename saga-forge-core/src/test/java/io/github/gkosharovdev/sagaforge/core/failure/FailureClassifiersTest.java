package io.github.gkosharovdev.sagaforge.core.failure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@link FailureClassifiers} (022 contracts/failure-classification.md C1, C2). */
class FailureClassifiersTest {

  static final class Rejected extends RuntimeException implements FinalFailure {}

  static final class Unavailable extends RuntimeException implements TransientFailure {}

  static final class DomainRejection extends RuntimeException {}

  private static final FailureClassifier DOMAIN_FINAL =
      ExceptionTypeClassifier.builder().finalOn(DomainRejection.class).build();

  @Test
  @DisplayName("C1 row 1: an Error is unclassified and classifiers are not asked")
  void error() {
    AtomicInteger asked = new AtomicInteger();
    FailureClassifiers classifiers =
        FailureClassifiers.of(
            List.of(
                failure -> {
                  asked.incrementAndGet();
                  return Optional.of(FailureVerdict.finalBy(RuntimeException.class));
                }));

    ClassifiedFailure result = classifiers.classify(new AssertionError("bug"));

    assertThat(result.classification()).isEqualTo(FailureClassification.UNCLASSIFIED);
    assertThat(result.source()).isEqualTo(ClassificationSource.NONE);
    assertThat(asked).hasValue(0);
  }

  @Test
  @DisplayName("C1 row 2: the first classifier with a verdict wins, before markers")
  void classifierFirst() {
    FailureClassifier noVerdict = failure -> Optional.empty();
    FailureClassifier transientAll =
        failure -> Optional.of(FailureVerdict.transientBy(failure.getClass()));
    FailureClassifiers classifiers = FailureClassifiers.of(List.of(noVerdict, transientAll));

    ClassifiedFailure result = classifiers.classify(new Rejected());

    assertThat(result.classification()).isEqualTo(FailureClassification.TRANSIENT);
    assertThat(result.source()).isEqualTo(ClassificationSource.CLASSIFIER);
    assertThat(result.causes().decidingType()).isEqualTo(Rejected.class.getName());
  }

  @Test
  @DisplayName("C1 row 2: a wrapped domain type found by the type-list classifier")
  void wrappedDomainType() {
    RuntimeException wrapped = new IllegalStateException("proxy", new DomainRejection());

    ClassifiedFailure result = FailureClassifiers.of(List.of(DOMAIN_FINAL)).classify(wrapped);

    assertThat(result.classification()).isEqualTo(FailureClassification.FINAL);
    assertThat(result.causes().outermost()).isEqualTo(IllegalStateException.class.getName());
    assertThat(result.causes().decidingType()).isEqualTo(DomainRejection.class.getName());
  }

  @Test
  @DisplayName("C1 row 3: markers decide without a classifier verdict")
  void markers() {
    FailureClassifiers classifiers = FailureClassifiers.of(List.of(DOMAIN_FINAL));

    ClassifiedFailure result =
        classifiers.classify(new IllegalStateException("w", new Unavailable()));

    assertThat(result.classification()).isEqualTo(FailureClassification.TRANSIENT);
    assertThat(result.source()).isEqualTo(ClassificationSource.MARKER);
    assertThat(result.causes().decidingType()).isEqualTo(Unavailable.class.getName());
  }

  @Test
  @DisplayName("C1 row 4: retryOn types give TRANSIENT after markers")
  void retryOn() {
    RuntimeException failure = new IllegalStateException("w", new SocketTimeoutException());

    ClassifiedFailure result =
        FailureClassifiers.none().classify(failure, List.of(SocketTimeoutException.class));

    assertThat(result.classification()).isEqualTo(FailureClassification.TRANSIENT);
    assertThat(result.source()).isEqualTo(ClassificationSource.RETRY_ON);
    assertThat(result.causes().decidingType()).isEqualTo(SocketTimeoutException.class.getName());
  }

  @Test
  @DisplayName("C1 row 5: nothing decides, the failure is unclassified")
  void unclassified() {
    ClassifiedFailure result = FailureClassifiers.none().classify(new IllegalStateException());

    assertThat(result.classification()).isEqualTo(FailureClassification.UNCLASSIFIED);
    assertThat(result.source()).isEqualTo(ClassificationSource.NONE);
    assertThat(result.causes().decidingType()).isNull();
  }

  @Test
  @DisplayName("C2: a throwing classifier counts as no verdict; an Error from it propagates")
  void faultyClassifiers() {
    FailureClassifier throwing =
        failure -> {
          throw new IllegalStateException("broken classifier");
        };
    FailureClassifier erroring =
        failure -> {
          throw new AssertionError("bug");
        };

    ClassifiedFailure result =
        FailureClassifiers.of(List.of(throwing, DOMAIN_FINAL)).classify(new DomainRejection());

    assertThat(result.classification()).isEqualTo(FailureClassification.FINAL);
    assertThatThrownBy(
            () -> FailureClassifiers.of(List.of(erroring)).classify(new IllegalStateException()))
        .isInstanceOf(AssertionError.class);
  }

  @Test
  @DisplayName("null arguments are rejected; of(empty) is none()")
  void validation() {
    assertThat(FailureClassifiers.of(List.of())).isSameAs(FailureClassifiers.none());
    assertThatThrownBy(() -> FailureClassifiers.of(null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> FailureClassifiers.none().classify(null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> FailureClassifiers.none().classify(new RuntimeException(), null))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
