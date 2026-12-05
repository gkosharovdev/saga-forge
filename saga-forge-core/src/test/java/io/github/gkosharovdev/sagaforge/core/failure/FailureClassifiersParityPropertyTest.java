package io.github.gkosharovdev.sagaforge.core.failure;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/**
 * {@link FailureClassifiers#none()} classifies exactly as Saga Forge did before classifiers: the
 * markers, then the step's {@code retryOn} types (022 contracts/failure-classification.md C3).
 */
class FailureClassifiersParityPropertyTest {

  static final class Final extends RuntimeException implements FinalFailure {}

  static final class Transient extends RuntimeException implements TransientFailure {}

  static final class Retryable extends SocketTimeoutException {}

  static final class Plain extends RuntimeException {}

  static final class Looping extends RuntimeException {
    private Throwable next;

    @Override
    public synchronized Throwable getCause() {
      return next;
    }
  }

  @Property(tries = 1000)
  void noneEqualsMarkersThenRetryOn(
      @ForAll("chains") Throwable failure, @ForAll boolean withRetryOn) {
    List<Class<? extends Throwable>> retryOn =
        withRetryOn ? List.of(SocketTimeoutException.class) : List.of();

    ClassifiedFailure result = FailureClassifiers.none().classify(failure, retryOn);

    assertThat(result.classification()).isEqualTo(legacy(failure, retryOn));
    assertThat(result.causes().outermost()).isEqualTo(failure.getClass().getName());
  }

  /** The 0.6.x rule: runtime's former {@code FailureClassifier.classify}. */
  private static FailureClassification legacy(
      Throwable failure, List<Class<? extends Throwable>> retryOn) {
    FailureClassification marked = FailureClassification.of(failure);
    if (marked != FailureClassification.UNCLASSIFIED || failure instanceof Error) {
      return marked;
    }
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    for (Throwable element = failure;
        element != null && seen.add(element);
        element = element.getCause()) {
      for (Class<? extends Throwable> type : retryOn) {
        if (type.isInstance(element)) {
          return FailureClassification.TRANSIENT;
        }
      }
    }
    return FailureClassification.UNCLASSIFIED;
  }

  @Provide
  Arbitrary<Throwable> chains() {
    Arbitrary<Integer> kinds = Arbitraries.integers().between(0, 5);
    return kinds
        .list()
        .ofMinSize(1)
        .ofMaxSize(20)
        .flatMap(list -> Arbitraries.of(true, false).map(cyclic -> build(list, cyclic)));
  }

  private static Throwable build(List<Integer> kinds, boolean cyclic) {
    List<Throwable> elements = new ArrayList<>();
    for (int kind : kinds) {
      elements.add(
          switch (kind) {
            case 0 -> new Final();
            case 1 -> new Transient();
            case 2 -> new Retryable();
            case 3 -> new Plain();
            case 4 -> new Looping();
            default -> new AssertionError("bug");
          });
    }
    for (int i = 0; i < elements.size() - 1; i++) {
      link(elements.get(i), elements.get(i + 1));
    }
    if (cyclic && elements.get(elements.size() - 1) instanceof Looping last) {
      last.next = elements.get(0);
    }
    return elements.get(0);
  }

  private static void link(Throwable outer, Throwable inner) {
    if (outer instanceof Looping looping) {
      looping.next = inner;
    } else {
      outer.initCause(inner);
    }
  }
}
