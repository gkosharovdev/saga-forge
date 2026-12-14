package io.github.gkosharovdev.sagaforge.core.spi;

import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.failure.FailureCauses;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;

/**
 * A transport's report that an outbox command failed for good, handed to {@link
 * CommandReceiver#receiveFailure} ({@code specs/012-outbox-command-failure-feedback} FR-004,
 * FR-006). Since {@code specs/022-outbox-failure-policy} every given-up command is reported, also
 * one sent outside a saga: then {@link #sagaId()} and {@link #senderName()} are {@code null}.
 *
 * <p>The report carries no failure message: what the handler said stays with the transport's
 * set-aside record, never in saga state or outcome events. Two reports of the same failed delivery
 * are equal.
 *
 * <p>The canonical constructor throws {@link IllegalArgumentException} if {@code commandId} is
 * {@code null}, {@code classification} is not {@code FINAL} or {@code EXHAUSTED}, {@code causeType}
 * is blank, {@code attempts < 1}, or {@code causes} does not start with {@code causeType}. A {@code
 * null} {@code causes} is {@link FailureCauses#unknown(String) unknown(causeType)}.
 *
 * @param commandId the command's identity; when saga-scoped it names the instance and the sender
 * @param classification {@code FINAL} (the handler marked the failure final) or {@code EXHAUSTED}
 *     (the transport's attempts were used up)
 * @param causeType fully qualified class name of the last failure
 * @param attempts handler attempts made, including the last; at least 1
 * @param causes the failure's cause chain and the type that decided its classification ({@code
 *     specs/022-outbox-failure-policy})
 */
public record CommandFailure(
    CommandId commandId,
    FailureClassification classification,
    String causeType,
    int attempts,
    FailureCauses causes) {

  public CommandFailure {
    if (commandId == null) {
      throw new IllegalArgumentException("commandId must not be null");
    }
    if (classification != FailureClassification.FINAL
        && classification != FailureClassification.EXHAUSTED) {
      throw new IllegalArgumentException(
          "classification must be FINAL or EXHAUSTED, but is " + classification);
    }
    if (causeType == null || causeType.isBlank()) {
      throw new IllegalArgumentException("causeType must not be blank");
    }
    if (attempts < 1) {
      throw new IllegalArgumentException("attempts must be at least 1, but is " + attempts);
    }
    if (causes == null) {
      causes = FailureCauses.unknown(causeType);
    } else if (!causes.outermost().equals(causeType)) {
      throw new IllegalArgumentException(
          "causes must start with causeType "
              + causeType
              + ", but start with "
              + causes.outermost());
    }
  }

  /**
   * A report without the cause chain, as before {@code specs/022-outbox-failure-policy}.
   *
   * @throws IllegalArgumentException as the canonical constructor
   */
  public CommandFailure(
      CommandId commandId, FailureClassification classification, String causeType, int attempts) {
    this(commandId, classification, causeType, attempts, null);
  }

  /**
   * @return whether a saga sent the command, so that a saga can react to the report
   */
  public boolean sagaScoped() {
    return commandId.sagaScoped();
  }

  /**
   * @return the instance that sent the command, or {@code null} if no saga sent it
   */
  public String sagaId() {
    return commandId.sagaId();
  }

  /**
   * @return the step or compensation method that sent the command, or {@code null} if no saga sent
   *     it
   */
  public String senderName() {
    return commandId.stepName();
  }

  /**
   * @return the command type's stored name: its {@code @Command(name)}, or the fully qualified
   *     class name when it sets none
   */
  public String commandType() {
    return commandId.commandType();
  }
}
