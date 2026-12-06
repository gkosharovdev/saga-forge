package io.github.gkosharovdev.sagaforge.core.operations;

/** What an operator did to a set-aside message ({@code specs/023-message-operations}). */
public enum OperatorActionKind {
  /** Made due again with a fresh attempt count. */
  REDELIVERED,
  /** Withdrawn for good: cancelled and never delivered. */
  DISCARDED
}
