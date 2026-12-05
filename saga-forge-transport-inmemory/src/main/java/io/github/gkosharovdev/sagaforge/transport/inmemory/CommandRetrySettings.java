package io.github.gkosharovdev.sagaforge.transport.inmemory;

import java.time.Duration;

/**
 * A host's override of one outbox command type's retry budget ({@code
 * specs/022-outbox-failure-policy} contracts/command-retry-budget.md). Each component is optional:
 * a {@code null} falls back to the type's {@code @Command(retry = ...)} value, then to the
 * transport's global setting.
 *
 * <p>The wait before attempt {@code k >= 2} is {@code min(initialBackoff * multiplier^(k-2), cap)},
 * where {@code cap} is {@code maxBackoff}, or {@code initialBackoff} when {@code maxBackoff} is
 * zero.
 *
 * @param maxAttempts deliveries including the first, at least 1; {@code null} if unset
 * @param initialBackoff wait before the second attempt, not negative; {@code null} if unset
 * @param multiplier growth of the wait per further attempt, finite and at least 1.0; {@code null}
 *     if unset
 * @param maxBackoff longest wait, not negative, zero meaning {@code initialBackoff}; {@code null}
 *     if unset
 */
public record CommandRetrySettings(
    Integer maxAttempts, Duration initialBackoff, Double multiplier, Duration maxBackoff) {

  /**
   * @throws IllegalArgumentException if a present component is out of range
   */
  public CommandRetrySettings {
    if (maxAttempts != null && maxAttempts < 1) {
      throw new IllegalArgumentException("maxAttempts must be at least 1, but is " + maxAttempts);
    }
    notNegative(initialBackoff, "initialBackoff");
    notNegative(maxBackoff, "maxBackoff");
    if (multiplier != null && (!Double.isFinite(multiplier) || multiplier < 1.0)) {
      throw new IllegalArgumentException(
          "multiplier must be a finite number of at least 1.0, but is " + multiplier);
    }
  }

  /**
   * @return settings that override only the number of attempts
   */
  public static CommandRetrySettings maxAttempts(int maxAttempts) {
    return new CommandRetrySettings(maxAttempts, null, null, null);
  }

  private static void notNegative(Duration value, String name) {
    if (value != null && value.isNegative()) {
      throw new IllegalArgumentException(name + " must not be negative, but is " + value);
    }
  }
}
