package io.github.gkosharovdev.sagaforge.core.failure;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * The class names of a failure's cause chain, outermost first, and the type that decided its
 * classification ({@code specs/022-outbox-failure-policy} research R6).
 *
 * <p>Recorded beside the outermost {@code causeType} on command failures, saga failures,
 * compensation triggers and outcome triggers, so that a compensation can tell a wrapped domain
 * rejection by its domain type. Never a message or a stack trace.
 *
 * <p>The canonical constructor throws {@link IllegalArgumentException} if {@code types} is {@code
 * null}, empty, longer than {@link #MAX_TYPES} or holds a blank entry, or if {@code decidingType}
 * is set but not one of {@code types} while the chain is not {@code truncated} (a deciding element
 * past the bound is named without being listed).
 *
 * @param types fully qualified class names, outermost first; 1 to {@link #MAX_TYPES} entries
 * @param truncated the chain went on past {@link #MAX_TYPES} entries or returned to an element
 *     already seen
 * @param decidingType the class name of the chain element that decided the classification, or
 *     {@code null} when no classifier, marker or {@code retryOn} type decided it
 */
public record FailureCauses(List<String> types, boolean truncated, String decidingType) {

  /** The most cause-chain entries kept. */
  public static final int MAX_TYPES = 16;

  /** Validates and copies {@code types}. */
  public FailureCauses {
    if (types == null || types.isEmpty()) {
      throw new IllegalArgumentException("types must not be empty");
    }
    if (types.size() > MAX_TYPES) {
      throw new IllegalArgumentException(
          "types must hold at most " + MAX_TYPES + " entries, but holds " + types.size());
    }
    for (String type : types) {
      if (type == null || type.isBlank()) {
        throw new IllegalArgumentException("types must not hold a blank entry: " + types);
      }
    }
    types = List.copyOf(types);
    if (decidingType != null && !truncated && !types.contains(decidingType)) {
      throw new IllegalArgumentException(
          "decidingType " + decidingType + " is not in the cause chain " + types);
    }
  }

  /**
   * The cause chain of {@code failure}, walked with {@link Throwable#getCause()} from {@code
   * failure} until the end, an element already seen or {@link #MAX_TYPES} entries.
   *
   * @param failure the failure; must not be {@code null}
   * @param decidingType the class that decided the classification, or {@code null}; when set it
   *     should be the class of an element of the chain
   * @return the chain
   * @throws IllegalArgumentException if {@code failure} is {@code null}, or {@code decidingType} is
   *     not in a chain that was recorded in full
   */
  public static FailureCauses of(Throwable failure, Class<?> decidingType) {
    if (failure == null) {
      throw new IllegalArgumentException("failure must not be null");
    }
    List<String> types = new ArrayList<>();
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    boolean truncated = false;
    for (Throwable element = failure; element != null; element = element.getCause()) {
      if (!seen.add(element) || types.size() == MAX_TYPES) {
        truncated = true;
        break;
      }
      types.add(element.getClass().getName());
    }
    return new FailureCauses(
        types, truncated, decidingType == null ? null : decidingType.getName());
  }

  /**
   * The chain known only by its outermost type, as for failures recorded before {@code
   * specs/022-outbox-failure-policy}.
   *
   * @param causeType the outermost type; must not be blank
   * @return a one-entry chain with no deciding type
   * @throws IllegalArgumentException if {@code causeType} is blank
   */
  public static FailureCauses unknown(String causeType) {
    if (causeType == null || causeType.isBlank()) {
      throw new IllegalArgumentException("causeType must not be blank");
    }
    return new FailureCauses(List.of(causeType), false, null);
  }

  /**
   * @return the outermost type, the failure as thrown
   */
  public String outermost() {
    return types.get(0);
  }
}
