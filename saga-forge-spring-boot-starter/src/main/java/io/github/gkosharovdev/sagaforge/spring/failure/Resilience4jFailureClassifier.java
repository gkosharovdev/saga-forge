package io.github.gkosharovdev.sagaforge.spring.failure;

import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifier;
import io.github.gkosharovdev.sagaforge.core.failure.FailureVerdict;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Optional;
import java.util.Set;

/**
 * Calls an open circuit breaker ({@code CallNotPermittedException}) and a full bulkhead ({@code
 * BulkheadFullException}) transient, anywhere in the cause chain; has no verdict on anything else.
 * A breaker's {@code ignoreExceptions} and {@code recordExceptions} are not read: they say what the
 * breaker counts, not whether a failure is worth retrying.
 *
 * <p>The types are matched by name, so either Resilience4j module may be absent.
 *
 * <p>Immutable; thread-safe.
 */
final class Resilience4jFailureClassifier implements FailureClassifier {

  @Override
  public Optional<FailureVerdict> classify(Throwable failure) {
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    for (Throwable element = failure;
        element != null && seen.add(element);
        element = element.getCause()) {
      if (rejection(element.getClass())) {
        return Optional.of(FailureVerdict.transientBy(element.getClass()));
      }
    }
    return Optional.empty();
  }

  static final Set<String> REJECTIONS =
      Set.of(
          "io.github.resilience4j.circuitbreaker.CallNotPermittedException",
          "io.github.resilience4j.bulkhead.BulkheadFullException");

  private static boolean rejection(Class<?> type) {
    for (Class<?> candidate = type; candidate != null; candidate = candidate.getSuperclass()) {
      if (REJECTIONS.contains(candidate.getName())) {
        return true;
      }
    }
    return false;
  }

  @Override
  public String toString() {
    return "Resilience4jFailureClassifier";
  }
}
