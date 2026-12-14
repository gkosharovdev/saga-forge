package io.github.gkosharovdev.sagaforge.core.command;

import io.github.gkosharovdev.sagaforge.core.failure.FailureCauses;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailure;
import java.time.Instant;

/**
 * A framework event: an outbox command that no saga sent failed for good ({@code
 * specs/022-outbox-failure-policy} FR-013). The runtime records it in the same transaction that
 * sets the command aside, and the outbox delivers it like an outcome event: to application
 * listeners, never to a saga.
 *
 * <p>It carries no command payload, failure message or metadata. A sender that used an {@link
 * IdempotencyKey} can recompute {@link #commandId()} with {@link CommandId#keyed(Class,
 * IdempotencyKey)} and so find its own command ({@link CommandId#keyed()} tells whether it can).
 *
 * <p>The canonical constructor throws {@link IllegalArgumentException} if a component is {@code
 * null} or blank, {@code eventId} is not {@code commandId.value() + ":FAILED"}, {@code commandType}
 * differs from the identity's, {@code classification} is not {@code FINAL} or {@code EXHAUSTED}, or
 * {@code attempts < 1}.
 *
 * @param eventId {@code commandId.value() + ":FAILED"}
 * @param commandId the failed command's identity
 * @param commandType the command type's stored name: its {@code @Command(name)}, or the fully
 *     qualified class name when it sets none
 * @param classification {@code FINAL} or {@code EXHAUSTED}
 * @param causes the failure's cause chain and the type that decided its classification
 * @param attempts handler attempts made; at least 1
 * @param failedAt when the transport gave up
 */
public record CommandFailed(
    String eventId,
    CommandId commandId,
    String commandType,
    FailureClassification classification,
    FailureCauses causes,
    int attempts,
    Instant failedAt) {

  /** Validates every component. */
  public CommandFailed {
    if (commandId == null) {
      throw new IllegalArgumentException("commandId must not be null");
    }
    if (eventId == null || !eventId.equals(eventIdOf(commandId))) {
      throw new IllegalArgumentException(
          "eventId must be " + eventIdOf(commandId) + ", but is " + eventId);
    }
    if (commandType == null || !commandType.equals(commandId.commandType())) {
      throw new IllegalArgumentException(
          "commandType must be " + commandId.commandType() + ", but is " + commandType);
    }
    if (classification != FailureClassification.FINAL
        && classification != FailureClassification.EXHAUSTED) {
      throw new IllegalArgumentException(
          "classification must be FINAL or EXHAUSTED, but is " + classification);
    }
    if (causes == null) {
      throw new IllegalArgumentException("causes must not be null");
    }
    if (attempts < 1) {
      throw new IllegalArgumentException("attempts must be at least 1, but is " + attempts);
    }
    if (failedAt == null) {
      throw new IllegalArgumentException("failedAt must not be null");
    }
  }

  /**
   * The event for a transport's {@code report}, given up on at {@code failedAt}.
   *
   * @throws IllegalArgumentException if an argument is {@code null}
   */
  public static CommandFailed of(CommandFailure report, Instant failedAt) {
    if (report == null) {
      throw new IllegalArgumentException("report must not be null");
    }
    return new CommandFailed(
        eventIdOf(report.commandId()),
        report.commandId(),
        report.commandType(),
        report.classification(),
        report.causes(),
        report.attempts(),
        failedAt);
  }

  private static String eventIdOf(CommandId commandId) {
    return commandId.value() + ":FAILED";
  }
}
