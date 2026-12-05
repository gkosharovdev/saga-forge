package io.github.gkosharovdev.sagaforge.core.failure;

/**
 * A {@link FailureClassifier}'s answer: final or transient, and the cause-chain element's type that
 * decided it ({@code specs/022-outbox-failure-policy} research R2).
 *
 * <p>The canonical constructor throws {@link IllegalArgumentException} if {@code classification} is
 * not {@code FINAL} or {@code TRANSIENT}, or {@code decidingType} is {@code null}.
 *
 * @param classification {@link FailureClassification#FINAL} or {@link
 *     FailureClassification#TRANSIENT}
 * @param decidingType the class of the cause-chain element that decided
 */
public record FailureVerdict(
    FailureClassification classification, Class<? extends Throwable> decidingType) {

  /** Validates both components. */
  public FailureVerdict {
    if (classification != FailureClassification.FINAL
        && classification != FailureClassification.TRANSIENT) {
      throw new IllegalArgumentException(
          "classification must be FINAL or TRANSIENT, but is " + classification);
    }
    if (decidingType == null) {
      throw new IllegalArgumentException("decidingType must not be null");
    }
  }

  /**
   * @param decidingType the class of the element that decided; must not be {@code null}
   * @return a {@code FINAL} verdict
   */
  public static FailureVerdict finalBy(Class<? extends Throwable> decidingType) {
    return new FailureVerdict(FailureClassification.FINAL, decidingType);
  }

  /**
   * @param decidingType the class of the element that decided; must not be {@code null}
   * @return a {@code TRANSIENT} verdict
   */
  public static FailureVerdict transientBy(Class<? extends Throwable> decidingType) {
    return new FailureVerdict(FailureClassification.TRANSIENT, decidingType);
  }
}
