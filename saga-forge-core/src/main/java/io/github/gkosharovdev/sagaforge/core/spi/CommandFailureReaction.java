package io.github.gkosharovdev.sagaforge.core.spi;

/**
 * How the engine handled a given-up outbox command's failure report ({@code
 * specs/023-message-operations} contracts/command-failure-reaction.md), passed to the transport
 * together with the transaction that sets the message aside, so it can be stored with the message.
 * It decides whether an operator may redeliver the command.
 */
public enum CommandFailureReaction {
  /**
   * The sending saga instance reacted: it started compensating, or recorded a failed compensation,
   * because of this failure. Redelivering the command would run it after its undo.
   */
  SENDER_REACTED,
  /** A saga-scoped report changed nothing (instance missing or ended, sender unknown, ...). */
  IGNORED,
  /** No saga sent the command; the engine announced a {@code CommandFailed} event. */
  ANNOUNCED,
  /** A receiver written before the reaction existed handled the report. */
  UNKNOWN
}
