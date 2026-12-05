package io.github.gkosharovdev.sagaforge.core.failure;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/**
 * Property 52 ({@code specs/022-outbox-failure-policy} contracts/failure-classification.md C1): for
 * generated cause chains, classifier lists and {@code retryOn} types, {@link
 * FailureClassifiers#classify} decides as the precedence table says: an {@code Error} is
 * unclassified, then the first classifier's verdict, then the markers, then {@code retryOn}, else
 * unclassified; the deciding type and source follow the deciding rule.
 */
class ClassificationPrecedenceProperty {

  static final class Final extends RuntimeException implements FinalFailure {}

  static final class Transient extends RuntimeException implements TransientFailure {}

  static final class Retryable extends SocketTimeoutException {}

  static final class Plain extends RuntimeException {}

  static final class Listed extends RuntimeException {}

  /** Which types the generated classifier lists. */
  enum Classifiers {
    NONE,
    LISTED_FINAL,
    LISTED_TRANSIENT,
    PLAIN_FINAL_RETRYABLE_TRANSIENT,
    TWO_CLASSIFIERS
  }

  record Expected(FailureClassification classification, ClassificationSource source, Class<?> by) {}

  @Property(tries = 1000)
  void followsThePrecedenceTable(
      @ForAll("chains") List<Integer> kinds,
      @ForAll boolean errorOutside,
      @ForAll Classifiers classifiers,
      @ForAll boolean withRetryOn) {
    Throwable failure = build(kinds, errorOutside);
    List<Class<? extends Throwable>> retryOn =
        withRetryOn ? List.of(SocketTimeoutException.class) : List.of();

    ClassifiedFailure result = composition(classifiers).classify(failure, retryOn);
    Expected expected = oracle(failure, classifiers, withRetryOn);

    assertThat(result.classification()).isEqualTo(expected.classification());
    assertThat(result.source()).isEqualTo(expected.source());
    assertThat(result.causes().decidingType())
        .isEqualTo(expected.by() == null ? null : expected.by().getName());
    assertThat(result.causes().outermost()).isEqualTo(failure.getClass().getName());
  }

  @Provide
  Arbitrary<List<Integer>> chains() {
    return Arbitraries.integers().between(0, 4).list().ofMinSize(1).ofMaxSize(12);
  }

  private static FailureClassifiers composition(Classifiers classifiers) {
    return switch (classifiers) {
      case NONE -> FailureClassifiers.none();
      case LISTED_FINAL ->
          FailureClassifiers.of(
              List.of(ExceptionTypeClassifier.builder().finalOn(Listed.class).build()));
      case LISTED_TRANSIENT ->
          FailureClassifiers.of(
              List.of(ExceptionTypeClassifier.builder().transientOn(Listed.class).build()));
      case PLAIN_FINAL_RETRYABLE_TRANSIENT ->
          FailureClassifiers.of(
              List.of(
                  ExceptionTypeClassifier.builder()
                      .finalOn(Plain.class)
                      .transientOn(Retryable.class)
                      .build()));
      case TWO_CLASSIFIERS ->
          FailureClassifiers.of(
              List.of(
                  ExceptionTypeClassifier.builder().transientOn(Listed.class).build(),
                  ExceptionTypeClassifier.builder().finalOn(Listed.class, Plain.class).build()));
    };
  }

  /** C1, written out independently of the implementation. */
  private static Expected oracle(Throwable failure, Classifiers classifiers, boolean withRetryOn) {
    if (failure instanceof Error) {
      return new Expected(FailureClassification.UNCLASSIFIED, ClassificationSource.NONE, null);
    }
    List<Throwable> chain = new ArrayList<>();
    for (Throwable element = failure; element != null; element = element.getCause()) {
      chain.add(element);
    }
    for (List<Rule> classifier : rules(classifiers)) {
      for (Throwable element : chain) {
        // Final wins at one element; the outermost listed element decides.
        Rule match =
            classifier.stream()
                .filter(rule -> rule.type().isInstance(element))
                .min((a, b) -> a.classification() == FailureClassification.FINAL ? -1 : 1)
                .orElse(null);
        if (match != null) {
          return new Expected(
              match.classification(), ClassificationSource.CLASSIFIER, element.getClass());
        }
      }
    }
    for (Throwable element : chain) {
      if (element instanceof FinalFailure) {
        return new Expected(
            FailureClassification.FINAL, ClassificationSource.MARKER, element.getClass());
      }
      if (element instanceof TransientFailure) {
        return new Expected(
            FailureClassification.TRANSIENT, ClassificationSource.MARKER, element.getClass());
      }
    }
    if (withRetryOn) {
      for (Throwable element : chain) {
        if (element instanceof SocketTimeoutException) {
          return new Expected(
              FailureClassification.TRANSIENT, ClassificationSource.RETRY_ON, element.getClass());
        }
      }
    }
    return new Expected(FailureClassification.UNCLASSIFIED, ClassificationSource.NONE, null);
  }

  private record Rule(Class<?> type, FailureClassification classification) {}

  private static List<List<Rule>> rules(Classifiers classifiers) {
    Rule listedFinal = new Rule(Listed.class, FailureClassification.FINAL);
    Rule listedTransient = new Rule(Listed.class, FailureClassification.TRANSIENT);
    return switch (classifiers) {
      case NONE -> List.of();
      case LISTED_FINAL -> List.of(List.of(listedFinal));
      case LISTED_TRANSIENT -> List.of(List.of(listedTransient));
      case PLAIN_FINAL_RETRYABLE_TRANSIENT ->
          List.of(
              List.of(
                  new Rule(Plain.class, FailureClassification.FINAL),
                  new Rule(Retryable.class, FailureClassification.TRANSIENT)));
      case TWO_CLASSIFIERS ->
          List.of(
              List.of(listedTransient),
              List.of(listedFinal, new Rule(Plain.class, FailureClassification.FINAL)));
    };
  }

  private static Throwable build(List<Integer> kinds, boolean errorOutside) {
    Throwable inner = null;
    for (int i = kinds.size() - 1; i >= 0; i--) {
      Throwable element =
          switch (kinds.get(i)) {
            case 0 -> new Final();
            case 1 -> new Transient();
            case 2 -> new Retryable();
            case 3 -> new Plain();
            default -> new Listed();
          };
      if (inner != null) {
        element.initCause(inner);
      }
      inner = element;
    }
    return errorOutside ? new AssertionError("wrapped", inner) : inner;
  }
}
