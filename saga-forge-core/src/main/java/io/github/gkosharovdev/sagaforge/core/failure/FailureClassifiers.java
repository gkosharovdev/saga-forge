package io.github.gkosharovdev.sagaforge.core.failure;

import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The one classification Saga Forge applies to a failure, shared by saga steps, compensations and
 * the outbox relay ({@code specs/022-outbox-failure-policy} contracts/failure-classification.md,
 * Property 52).
 *
 * <p>{@link #classify(Throwable, Collection)} decides in this order:
 *
 * <ol>
 *   <li>An {@link Error} is {@code UNCLASSIFIED}; classifiers are not asked.
 *   <li>The {@linkplain #classifiers() classifiers}, in order: the first verdict wins. A classifier
 *       that throws a {@link RuntimeException} counts as having no verdict and is logged ({@code
 *       saga.failure.classifier.failed}).
 *   <li>The marker interfaces, as {@link FailureClassification#of(Throwable)} reads them.
 *   <li>The sender's {@code retryOn} types: an element of the cause chain that is an instance of
 *       one gives {@code TRANSIENT}.
 *   <li>Otherwise {@code UNCLASSIFIED}.
 * </ol>
 *
 * <p>What an {@code UNCLASSIFIED} failure leads to stays with the caller: a step does not retry it,
 * the relay retries it within the command's budget. {@link #none()} reproduces the classification
 * Saga Forge applied before classifiers existed.
 *
 * <p>Immutable and thread-safe if its classifiers are.
 */
public final class FailureClassifiers {

  private static final System.Logger LOGGER =
      System.getLogger("io.github.gkosharovdev.sagaforge.failure");

  private static final FailureClassifiers NONE = new FailureClassifiers(List.of());

  private final List<FailureClassifier> classifiers;

  private FailureClassifiers(List<FailureClassifier> classifiers) {
    this.classifiers = classifiers;
  }

  /**
   * @return a composition without classifiers: markers, then {@code retryOn}
   */
  public static FailureClassifiers none() {
    return NONE;
  }

  /**
   * @param classifiers the classifiers, asked in this order; must not be {@code null} or hold
   *     {@code null}
   * @return the composition
   * @throws IllegalArgumentException if {@code classifiers} is or holds {@code null}
   */
  public static FailureClassifiers of(List<? extends FailureClassifier> classifiers) {
    if (classifiers == null) {
      throw new IllegalArgumentException("classifiers must not be null");
    }
    for (FailureClassifier classifier : classifiers) {
      if (classifier == null) {
        throw new IllegalArgumentException("classifiers must not hold null");
      }
    }
    return classifiers.isEmpty() ? NONE : new FailureClassifiers(List.copyOf(classifiers));
  }

  /**
   * @return the classifiers, in the order they are asked; unmodifiable
   */
  public List<FailureClassifier> classifiers() {
    return classifiers;
  }

  /**
   * Classifies {@code failure} with no {@code retryOn} types.
   *
   * @param failure the failure; must not be {@code null}
   * @return the classification, its source and the cause chain
   * @throws IllegalArgumentException if {@code failure} is {@code null}
   */
  public ClassifiedFailure classify(Throwable failure) {
    return classify(failure, List.of());
  }

  /**
   * Classifies {@code failure} as described in the class comment.
   *
   * @param failure the failure; must not be {@code null}
   * @param retryOn the sender's types treated as transient when nothing else decided; may be empty,
   *     must not be {@code null}
   * @return the classification, its source and the cause chain; never {@code EXHAUSTED}
   * @throws IllegalArgumentException if an argument is {@code null}
   */
  public ClassifiedFailure classify(
      Throwable failure, Collection<Class<? extends Throwable>> retryOn) {
    if (failure == null) {
      throw new IllegalArgumentException("failure must not be null");
    }
    if (retryOn == null) {
      throw new IllegalArgumentException("retryOn must not be null");
    }
    if (failure instanceof Error) {
      return unclassified(failure);
    }
    for (FailureClassifier classifier : classifiers) {
      Optional<FailureVerdict> verdict = ask(classifier, failure);
      if (verdict.isPresent()) {
        return new ClassifiedFailure(
            verdict.get().classification(),
            ClassificationSource.CLASSIFIER,
            FailureCauses.of(failure, verdict.get().decidingType()));
      }
    }
    List<Throwable> chain = chainOf(failure);
    FailureClassification marked = FailureClassification.of(failure);
    if (marked != FailureClassification.UNCLASSIFIED) {
      Class<?> decider = firstMarked(chain, marked);
      return new ClassifiedFailure(
          marked, ClassificationSource.MARKER, FailureCauses.of(failure, decider));
    }
    for (Throwable element : chain) {
      for (Class<? extends Throwable> retryable : retryOn) {
        if (retryable.isInstance(element)) {
          return new ClassifiedFailure(
              FailureClassification.TRANSIENT,
              ClassificationSource.RETRY_ON,
              FailureCauses.of(failure, element.getClass()));
        }
      }
    }
    return unclassified(failure);
  }

  private static ClassifiedFailure unclassified(Throwable failure) {
    return new ClassifiedFailure(
        FailureClassification.UNCLASSIFIED,
        ClassificationSource.NONE,
        FailureCauses.of(failure, null));
  }

  private static Optional<FailureVerdict> ask(FailureClassifier classifier, Throwable failure) {
    Optional<FailureVerdict> verdict;
    try {
      verdict = classifier.classify(failure);
    } catch (RuntimeException broken) {
      LOGGER.log(
          Level.WARNING,
          "saga.failure.classifier.failed classifier=" + classifier.getClass().getName(),
          broken);
      return Optional.empty();
    }
    return verdict == null ? Optional.empty() : verdict;
  }

  /** The element whose marker decided: final wins over transient at one element. */
  private static Class<?> firstMarked(List<Throwable> chain, FailureClassification marked) {
    for (Throwable element : chain) {
      if (element instanceof FinalFailure) {
        return element.getClass();
      }
      if (element instanceof TransientFailure) {
        return element.getClass();
      }
    }
    throw new IllegalStateException("no element of the chain carries the " + marked + " marker");
  }

  private static List<Throwable> chainOf(Throwable failure) {
    List<Throwable> chain = new ArrayList<>();
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    for (Throwable element = failure;
        element != null && seen.add(element);
        element = element.getCause()) {
      chain.add(element);
    }
    return chain;
  }

  @Override
  public String toString() {
    return "FailureClassifiers" + classifiers;
  }
}
