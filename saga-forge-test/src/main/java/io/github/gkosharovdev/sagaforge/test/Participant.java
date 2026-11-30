package io.github.gkosharovdev.sagaforge.test;

/**
 * In-memory state that a rollback puts back: {@link #snapshot()} copies it, {@link #restore}
 * replaces it with an earlier copy. {@link InMemorySagaInfrastructure.Snapshot} restores its
 * participants in reverse order.
 */
interface Participant {

  /**
   * @return a copy of the current state, unaffected by later changes
   */
  Object snapshot();

  /** Replaces the current state with {@code snapshot}, taken earlier by {@link #snapshot()}. */
  void restore(Object snapshot);
}
