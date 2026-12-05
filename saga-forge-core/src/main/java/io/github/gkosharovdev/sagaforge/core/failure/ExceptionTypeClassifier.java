package io.github.gkosharovdev.sagaforge.core.failure;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * A {@link FailureClassifier} over lists of exception types: listed final types give {@code FINAL},
 * listed transient types {@code TRANSIENT} ({@code specs/022-outbox-failure-policy}
 * contracts/failure-classification.md C5).
 *
 * <p>The cause chain is walked outermost first; the first element that is an instance of a listed
 * type decides, so a domain rejection wrapped by a proxy or an application exception is still
 * found. At one element a final type wins over a transient one. This is how an application declares
 * a domain exception final without the domain depending on Saga Forge:
 *
 * <pre>{@code
 * FailureClassifier classifier = ExceptionTypeClassifier.builder()
 *     .finalOn(InsufficientCredit.class, OrderAlreadyShipped.class)
 *     .transientOn(SocketTimeoutException.class)
 *     .build();
 * }</pre>
 *
 * <p>Immutable and thread-safe.
 */
public final class ExceptionTypeClassifier implements FailureClassifier {

  private final List<Class<? extends Throwable>> finalTypes;
  private final List<Class<? extends Throwable>> transientTypes;

  private ExceptionTypeClassifier(Builder builder) {
    this.finalTypes = List.copyOf(builder.finalTypes);
    this.transientTypes = List.copyOf(builder.transientTypes);
  }

  /**
   * @return a builder with no types
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * @return the types classified final, in the order given; unmodifiable
   */
  public List<Class<? extends Throwable>> finalTypes() {
    return finalTypes;
  }

  /**
   * @return the types classified transient, in the order given; unmodifiable
   */
  public List<Class<? extends Throwable>> transientTypes() {
    return transientTypes;
  }

  @Override
  public Optional<FailureVerdict> classify(Throwable failure) {
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    for (Throwable element = failure;
        element != null && seen.add(element);
        element = element.getCause()) {
      if (matches(finalTypes, element)) {
        return Optional.of(FailureVerdict.finalBy(element.getClass()));
      }
      if (matches(transientTypes, element)) {
        return Optional.of(FailureVerdict.transientBy(element.getClass()));
      }
    }
    return Optional.empty();
  }

  private static boolean matches(List<Class<? extends Throwable>> types, Throwable element) {
    for (Class<? extends Throwable> type : types) {
      if (type.isInstance(element)) {
        return true;
      }
    }
    return false;
  }

  @Override
  public String toString() {
    return "ExceptionTypeClassifier[final="
        + names(finalTypes)
        + ", transient="
        + names(transientTypes)
        + "]";
  }

  private static List<String> names(List<Class<? extends Throwable>> types) {
    List<String> names = new ArrayList<>(types.size());
    types.forEach(type -> names.add(type.getName()));
    return names;
  }

  /** Collects the types; {@link #build()} validates them together. Not thread-safe. */
  public static final class Builder {

    private final Set<Class<? extends Throwable>> finalTypes = new LinkedHashSet<>();
    private final Set<Class<? extends Throwable>> transientTypes = new LinkedHashSet<>();

    private Builder() {}

    /**
     * Adds types whose instances are final failures.
     *
     * @param types exception types; none may be {@code null} or an {@link Error} type
     * @return this builder
     * @throws IllegalArgumentException if a type is {@code null} or an {@link Error} type
     */
    @SafeVarargs
    public final Builder finalOn(Class<? extends Throwable>... types) {
      add(finalTypes, types);
      return this;
    }

    /**
     * Adds types whose instances are transient failures.
     *
     * @param types exception types; none may be {@code null} or an {@link Error} type
     * @return this builder
     * @throws IllegalArgumentException if a type is {@code null} or an {@link Error} type
     */
    @SafeVarargs
    public final Builder transientOn(Class<? extends Throwable>... types) {
      add(transientTypes, types);
      return this;
    }

    /**
     * Adds types whose instances are final failures.
     *
     * @param types exception types; none may be {@code null} or an {@link Error} type
     * @return this builder
     * @throws IllegalArgumentException if {@code types} is or holds {@code null}, or holds an
     *     {@link Error} type
     */
    public Builder finalOn(Iterable<? extends Class<? extends Throwable>> types) {
      addAll(finalTypes, types);
      return this;
    }

    /**
     * Adds types whose instances are transient failures.
     *
     * @param types exception types; none may be {@code null} or an {@link Error} type
     * @return this builder
     * @throws IllegalArgumentException if {@code types} is or holds {@code null}, or holds an
     *     {@link Error} type
     */
    public Builder transientOn(Iterable<? extends Class<? extends Throwable>> types) {
      addAll(transientTypes, types);
      return this;
    }

    /**
     * @return the classifier
     * @throws IllegalArgumentException if a type is listed both final and transient
     */
    public ExceptionTypeClassifier build() {
      for (Class<? extends Throwable> type : finalTypes) {
        if (transientTypes.contains(type)) {
          throw new IllegalArgumentException(
              type.getName() + " is listed both as a final and as a transient failure type");
        }
      }
      return new ExceptionTypeClassifier(this);
    }

    private static void add(
        Set<Class<? extends Throwable>> target, Class<? extends Throwable>[] types) {
      if (types == null) {
        throw new IllegalArgumentException("types must not be null");
      }
      List<Class<? extends Throwable>> list = new ArrayList<>(types.length);
      Collections.addAll(list, types);
      addAll(target, list);
    }

    private static void addAll(
        Set<Class<? extends Throwable>> target,
        Iterable<? extends Class<? extends Throwable>> types) {
      if (types == null) {
        throw new IllegalArgumentException("types must not be null");
      }
      for (Class<? extends Throwable> type : types) {
        if (type == null) {
          throw new IllegalArgumentException("a failure type must not be null");
        }
        if (Error.class.isAssignableFrom(type)) {
          throw new IllegalArgumentException(
              type.getName() + " is an Error type; Errors are never classified");
        }
        target.add(type);
      }
    }
  }
}
