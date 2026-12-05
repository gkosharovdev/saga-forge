package io.github.gkosharovdev.sagaforge.core.failure;

/**
 * Which source decided a {@link ClassifiedFailure} ({@code specs/022-outbox-failure-policy}
 * research R2).
 */
public enum ClassificationSource {

  /** A configured {@link FailureClassifier}. */
  CLASSIFIER,

  /** A {@link FinalFailure} or {@link TransientFailure} marker in the cause chain. */
  MARKER,

  /** A {@code retryOn} type of the sender's retry policy. */
  RETRY_ON,

  /** Nothing decided: the failure is {@link FailureClassification#UNCLASSIFIED}. */
  NONE
}
