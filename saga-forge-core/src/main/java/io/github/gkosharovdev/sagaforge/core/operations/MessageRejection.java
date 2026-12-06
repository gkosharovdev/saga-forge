package io.github.gkosharovdev.sagaforge.core.operations;

/** Why an operator action on a message did not apply ({@code specs/023-message-operations}). */
public enum MessageRejection {
  /** No message has the id (never stored, or removed by retention). */
  NOT_FOUND,
  /** The message is not set aside. */
  WRONG_STATUS,
  /**
   * A saga-scoped command whose sending saga reacted to its failure (compensated, or recorded a
   * failed compensation): running it again would act after its undo (FR-008). Discard it instead.
   */
  SENDER_REACTED,
  /**
   * A saga-scoped command set aside before its sender's reaction was recorded, so it may have
   * reacted: treated as {@link #SENDER_REACTED}.
   */
  SENDER_REACTION_UNKNOWN,
  /** The message store or transport does not support the action. */
  NOT_SUPPORTED
}
