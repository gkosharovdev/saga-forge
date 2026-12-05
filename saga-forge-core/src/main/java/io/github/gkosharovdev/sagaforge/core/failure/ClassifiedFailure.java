package io.github.gkosharovdev.sagaforge.core.failure;

/**
 * The result of {@link FailureClassifiers#classify(Throwable, java.util.Collection)}: the
 * classification, the source that decided it and the failure's cause chain ({@code
 * specs/022-outbox-failure-policy} research R2).
 *
 * <p>The canonical constructor throws {@link IllegalArgumentException} if a component is {@code
 * null}, {@code classification} is {@code EXHAUSTED} (exhaustion is counted by the caller), or
 * {@code source} and {@code classification} disagree ({@code NONE} if and only if {@code
 * UNCLASSIFIED}; a deciding type if and only if a source decided).
 *
 * @param classification {@code FINAL}, {@code TRANSIENT} or {@code UNCLASSIFIED}
 * @param source what decided
 * @param causes the cause chain, with the deciding type unless {@code source} is {@code NONE}
 */
public record ClassifiedFailure(
    FailureClassification classification, ClassificationSource source, FailureCauses causes) {

  /** Validates the components. */
  public ClassifiedFailure {
    if (classification == null || source == null || causes == null) {
      throw new IllegalArgumentException("classification, source and causes must not be null");
    }
    if (classification == FailureClassification.EXHAUSTED) {
      throw new IllegalArgumentException("a classification is never EXHAUSTED; count attempts");
    }
    boolean none = source == ClassificationSource.NONE;
    if (none != (classification == FailureClassification.UNCLASSIFIED)) {
      throw new IllegalArgumentException(
          "source must be NONE if and only if the failure is UNCLASSIFIED, but is "
              + source
              + " for "
              + classification);
    }
    if (none != (causes.decidingType() == null)) {
      throw new IllegalArgumentException(
          "causes must name a deciding type if and only if a source decided");
    }
  }
}
