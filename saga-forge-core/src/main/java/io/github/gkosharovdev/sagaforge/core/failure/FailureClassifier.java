package io.github.gkosharovdev.sagaforge.core.failure;

import java.util.Optional;

/**
 * A policy that says whether a failure is worth retrying, consulted before the marker interfaces
 * ({@code specs/022-outbox-failure-policy}, Property 52).
 *
 * <p>Classifiers let an application classify types it does not own or cannot mark, such as a domain
 * exception in a module that depends on no Saga Forge type, or a resilience library's rejection.
 * They are composed in order by {@link FailureClassifiers}; the first verdict wins, then the {@link
 * FinalFailure}/{@link TransientFailure} markers decide, then the sender's {@code retryOn} types.
 * The same composition classifies a saga step's failure and an outbox command's.
 *
 * <p>An implementation sees the failure as thrown and may inspect its whole cause chain. It is
 * never called with an {@link Error}. It should be fast, side-effect free and thread-safe; if it
 * throws a {@link RuntimeException}, the composition treats it as having no verdict and logs it.
 *
 * <pre>{@code
 * FailureClassifier rateLimits = failure ->
 *     failure instanceof HttpStatusException http && http.status() == 429
 *         ? Optional.of(FailureVerdict.transientBy(HttpStatusException.class))
 *         : Optional.empty();
 * }</pre>
 *
 * @see ExceptionTypeClassifier
 */
@FunctionalInterface
public interface FailureClassifier {

  /**
   * Classifies {@code failure}.
   *
   * @param failure the failure as thrown; never {@code null} and never an {@link Error}
   * @return {@code FINAL} or {@code TRANSIENT} with the deciding type, or empty for no verdict
   */
  Optional<FailureVerdict> classify(Throwable failure);
}
