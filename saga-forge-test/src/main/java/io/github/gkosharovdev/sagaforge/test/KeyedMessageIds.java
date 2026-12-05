package io.github.gkosharovdev.sagaforge.test;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The ids of the keyed outbox commands and keyed scheduled commands the fixture stored since it was
 * created or reset ({@code specs/021-sender-command-identity}
 * contracts/fixture-and-spring-test.md): the fixture never forgets a stored message, so a key stays
 * used until {@code reset()}. A claim rolls back with the unit of work that made it.
 */
final class KeyedMessageIds implements Participant {

  private Set<String> stored = new LinkedHashSet<>();

  /**
   * @return whether {@code messageId} was not stored yet; it is stored from now on
   */
  synchronized boolean claim(String messageId) {
    return stored.add(messageId);
  }

  @Override
  public synchronized Object snapshot() {
    return Set.copyOf(stored);
  }

  @Override
  @SuppressWarnings("unchecked")
  public synchronized void restore(Object snapshot) {
    stored = new LinkedHashSet<>((Set<String>) snapshot);
  }
}
