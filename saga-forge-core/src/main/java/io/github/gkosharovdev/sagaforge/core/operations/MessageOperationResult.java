package io.github.gkosharovdev.sagaforge.core.operations;

import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;

/**
 * The outcome of an operator action on a message: {@link Applied}, or {@link NotApplied} with the
 * reason. A message in the wrong status is an expected outcome, so it is reported, not thrown.
 */
public sealed interface MessageOperationResult {

  /**
   * The action applied.
   *
   * <p>The canonical constructor throws {@link IllegalArgumentException} if {@code message} is
   * {@code null}.
   *
   * @param message the message as it is after the action, without its payload
   */
  record Applied(StoredMessage message) implements MessageOperationResult {

    public Applied {
      Checks.nonNull(message, "message");
    }
  }

  /**
   * The action did not apply; nothing was written.
   *
   * <p>The canonical constructor throws {@link IllegalArgumentException} if {@code reason} is
   * {@code null}; if {@code actualStatus} is present for {@code NOT_FOUND} or {@code NOT_SUPPORTED}
   * or absent for any other reason; or if {@code sagaId} is absent for {@code SENDER_REACTED} or
   * {@code SENDER_REACTION_UNKNOWN} or present for any other reason.
   *
   * @param reason why
   * @param actualStatus the message's status; {@code null} for {@code NOT_FOUND} and {@code
   *     NOT_SUPPORTED}
   * @param sagaId the sending saga instance, for {@code SENDER_REACTED} and {@code
   *     SENDER_REACTION_UNKNOWN}; otherwise {@code null}
   */
  record NotApplied(MessageRejection reason, MessageStatus actualStatus, String sagaId)
      implements MessageOperationResult {

    public NotApplied {
      Checks.nonNull(reason, "reason");
      boolean noStatus =
          reason == MessageRejection.NOT_FOUND || reason == MessageRejection.NOT_SUPPORTED;
      if (noStatus != (actualStatus == null)) {
        throw new IllegalArgumentException(
            "actualStatus must be null if and only if reason is NOT_FOUND or NOT_SUPPORTED, but"
                + " reason is "
                + reason
                + " and actualStatus is "
                + actualStatus);
      }
      boolean sender =
          reason == MessageRejection.SENDER_REACTED
              || reason == MessageRejection.SENDER_REACTION_UNKNOWN;
      if (sender != (sagaId != null)) {
        throw new IllegalArgumentException(
            "sagaId must be present if and only if reason is SENDER_REACTED or"
                + " SENDER_REACTION_UNKNOWN, but reason is "
                + reason
                + " and sagaId is "
                + sagaId);
      }
    }

    /**
     * @param reason {@code NOT_FOUND} or {@code NOT_SUPPORTED}
     * @return the result without a status or saga id
     */
    public static NotApplied of(MessageRejection reason) {
      return new NotApplied(reason, null, null);
    }

    /**
     * @param actualStatus the message's current status; non-null
     * @return {@code WRONG_STATUS} with that status
     */
    public static NotApplied wrongStatus(MessageStatus actualStatus) {
      return new NotApplied(MessageRejection.WRONG_STATUS, actualStatus, null);
    }
  }

  /**
   * @return whether the action applied
   */
  default boolean applied() {
    return this instanceof Applied;
  }
}
