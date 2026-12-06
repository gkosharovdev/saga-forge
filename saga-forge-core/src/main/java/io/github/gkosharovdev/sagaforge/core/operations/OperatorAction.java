package io.github.gkosharovdev.sagaforge.core.operations;

import java.time.Instant;

/**
 * An operator's action on a stored message, kept with the message ({@code
 * specs/023-message-operations} FR-010): only the latest action is stored.
 *
 * <p>The canonical constructor throws {@link IllegalArgumentException} if {@code kind} or {@code
 * at} is {@code null}, or {@code operator} or {@code reason} is blank or longer than {@link
 * OperatorRequest}'s limits.
 *
 * @param kind what was done
 * @param operator who did it
 * @param reason why
 * @param at when
 */
public record OperatorAction(OperatorActionKind kind, String operator, String reason, Instant at) {

  public OperatorAction {
    Checks.nonNull(kind, "kind");
    Checks.nonBlank(operator, "operator", OperatorRequest.MAX_OPERATOR_LENGTH);
    Checks.nonBlank(reason, "reason", OperatorRequest.MAX_REASON_LENGTH);
    Checks.nonNull(at, "at");
  }

  /**
   * @param kind what was done; non-null
   * @param request who asked and why; non-null
   * @param at when; non-null
   * @return the action
   */
  public static OperatorAction of(OperatorActionKind kind, OperatorRequest request, Instant at) {
    Checks.nonNull(request, "request");
    return new OperatorAction(kind, request.operator(), request.reason(), at);
  }
}
