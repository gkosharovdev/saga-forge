package io.github.gkosharovdev.sagaforge.transport.inmemory.internal;

import io.github.gkosharovdev.sagaforge.core.annotation.RetryPolicy;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.transport.inmemory.CommandRetrySettings;
import io.github.gkosharovdev.sagaforge.transport.inmemory.TransportSettings;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The retry budget of each outbox command type ({@code specs/022-outbox-failure-policy}
 * contracts/command-retry-budget.md "Resolution"): the host's {@link CommandRetrySettings} for the
 * class name, whose unset fields fall back to the type's {@code @Command(retry = ...)}, then to the
 * transport's global settings; else the declared budget; else the global settings. {@code retryOn}
 * comes from the declaration only. Resolved once per class name. Thread-safe.
 */
final class CommandRetryBudgets {

  /**
   * One command type's budget.
   *
   * @param maxAttempts deliveries including the first
   * @param initialBackoff wait before the second attempt
   * @param multiplier growth per further attempt; ignored by the global budget
   * @param maxBackoff longest wait
   * @param declared whether a declaration or an override applies; the global budget doubles its
   *     wait as {@link Backoff#after} does
   * @param retryOn the declaration's transient types
   */
  record Budget(
      int maxAttempts,
      Duration initialBackoff,
      double multiplier,
      Duration maxBackoff,
      boolean declared,
      List<Class<? extends Throwable>> retryOn) {

    /**
     * @param attempts the attempts made so far, including the one that just failed; at least 1
     * @return the wait before the next attempt: {@code min(initial * multiplier^(attempts-1), cap)}
     *     for a declared budget, {@link Backoff#after} for the global one
     */
    Duration waitAfter(int attempts) {
      if (!declared) {
        return Backoff.after(attempts, initialBackoff, maxBackoff);
      }
      Duration cap = maxBackoff.isZero() ? initialBackoff : maxBackoff;
      double millis = initialBackoff.toMillis() * Math.pow(multiplier, attempts - 1);
      return millis >= cap.toMillis() ? cap : Duration.ofMillis((long) millis);
    }
  }

  private final TransportSettings settings;
  private final DomainTypes domainTypes;
  private final Map<String, Budget> cache = new ConcurrentHashMap<>();

  CommandRetryBudgets(TransportSettings settings, DomainTypes domainTypes) {
    this.settings = settings;
    this.domainTypes = domainTypes;
  }

  /**
   * @param commandType the command's stored payload type: its stable name ({@code
   *     specs/024-stable-message-names}), which is its class name unless it declares one
   * @return its budget; the global one for an unknown or unloadable class without an override
   */
  Budget budgetFor(String commandType) {
    return budgetFor(commandType, null);
  }

  /**
   * @param commandType the command's stored payload type
   * @param commandClass the class of the decoded payload, or {@code null} to load {@code
   *     commandType} as a class name
   * @return its budget; a host override may name the type by its stable name or its class name
   */
  Budget budgetFor(String commandType, Class<?> commandClass) {
    return cache.computeIfAbsent(commandType, name -> resolve(name, commandClass));
  }

  private Budget resolve(String commandType, Class<?> knownClass) {
    Optional<Class<?>> commandClass =
        knownClass != null ? Optional.of(knownClass) : load(commandType);
    Optional<RetryPolicy> declared =
        commandClass.flatMap(type -> domainTypes.commandRetry(type).stream().findFirst());
    CommandRetrySettings override = settings.commandRetry().get(commandType);
    if (override == null && commandClass.isPresent()) {
      override = settings.commandRetry().get(commandClass.get().getName());
    }
    List<Class<? extends Throwable>> retryOn =
        declared
            .map(policy -> List.<Class<? extends Throwable>>of(policy.retryOn()))
            .orElse(List.of());
    if (declared.isEmpty() && override == null) {
      return new Budget(
          settings.maxAttempts(),
          settings.initialBackoff(),
          2.0,
          settings.maxBackoff(),
          false,
          List.of());
    }
    int maxAttempts =
        override != null && override.maxAttempts() != null
            ? override.maxAttempts()
            : declared.map(RetryPolicy::maxAttempts).orElse(settings.maxAttempts());
    Duration initial =
        override != null && override.initialBackoff() != null
            ? override.initialBackoff()
            : declared
                .map(policy -> Duration.ofMillis(policy.initialBackoffMillis()))
                .orElse(settings.initialBackoff());
    double multiplier =
        override != null && override.multiplier() != null
            ? override.multiplier()
            : declared.map(RetryPolicy::multiplier).orElse(2.0);
    Duration max =
        override != null && override.maxBackoff() != null
            ? override.maxBackoff()
            : declared
                .map(policy -> Duration.ofMillis(policy.maxBackoffMillis()))
                .orElse(settings.maxBackoff());
    return new Budget(maxAttempts, initial, multiplier, max, true, retryOn);
  }

  private static Optional<Class<?>> load(String commandType) {
    try {
      return Optional.of(
          Class.forName(commandType, false, Thread.currentThread().getContextClassLoader()));
    } catch (ClassNotFoundException | LinkageError unloadable) {
      return Optional.empty();
    }
  }
}
