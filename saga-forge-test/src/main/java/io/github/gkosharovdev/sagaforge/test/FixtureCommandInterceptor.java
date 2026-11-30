package io.github.gkosharovdev.sagaforge.test;

import io.github.gkosharovdev.sagaforge.core.spi.CommandInterceptor;
import io.github.gkosharovdev.sagaforge.core.spi.CommandInvocation;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Sees every command handling of the runtime (research §2): applies the failure rules, records the
 * command, and runs its handler only if the test registered it (FR-011, FR-012). A record joins the
 * handling transaction: the committed commands are a {@link Participant}, so a rollback drops the
 * records its transaction added (research §3).
 *
 * <p>With {@code handleAll}, as in a Spring context test, every command with a handler runs and no
 * failure rule applies.
 */
final class FixtureCommandInterceptor implements CommandInterceptor, Participant {

  private final List<CommandFailureRule> rules;
  private final Set<Class<?>> handledTypes;
  private final boolean handleAll;
  private final ThreadLocal<Boolean> deliveringOutbox = ThreadLocal.withInitial(() -> false);
  private List<RecordedCommand> attempts = new ArrayList<>();
  private List<RecordedCommand> committed = new ArrayList<>();

  /**
   * @param rules the failure rules, first match wins
   * @param handledTypes the command types whose handlers run
   * @param handleAll whether every command with a handler runs, whatever {@code handledTypes}
   */
  FixtureCommandInterceptor(
      List<CommandFailureRule> rules, Set<Class<?>> handledTypes, boolean handleAll) {
    this.rules = List.copyOf(rules);
    this.handledTypes = Set.copyOf(handledTypes);
    this.handleAll = handleAll;
  }

  @Override
  public void intercept(CommandInvocation invocation) {
    Object command = invocation.command();
    RecordedCommand.Delivery delivery =
        deliveringOutbox.get()
            ? RecordedCommand.Delivery.OUTBOX
            : RecordedCommand.Delivery.IN_UNIT_OF_WORK;
    int attempt =
        1
            + (int)
                attemptsSnapshot().stream()
                    .filter(earlier -> earlier.commandId().equals(invocation.commandId()))
                    .count();
    for (CommandFailureRule rule : rules) {
      if (rule.matches(command)) {
        record(
            new RecordedCommand(
                command, invocation.commandId(), delivery, attempt, false, invocation.metadata()));
        throw rule.fail();
      }
    }
    boolean handle =
        invocation.hasHandler() && (handleAll || handledTypes.contains(command.getClass()));
    record(
        new RecordedCommand(
            command, invocation.commandId(), delivery, attempt, handle, invocation.metadata()));
    if (handle) {
      invocation.proceed();
    }
  }

  /** Marks the handlings that follow on this thread as deliveries of outbox commands. */
  void deliveringOutbox(boolean delivering) {
    deliveringOutbox.set(delivering);
  }

  synchronized List<RecordedCommand> attemptsSnapshot() {
    return List.copyOf(attempts);
  }

  synchronized List<RecordedCommand> committedSnapshot() {
    return List.copyOf(committed);
  }

  /** Forgets every record. */
  synchronized void clear() {
    attempts = new ArrayList<>();
    committed = new ArrayList<>();
  }

  @Override
  public synchronized Object snapshot() {
    return List.copyOf(committed);
  }

  @Override
  @SuppressWarnings("unchecked")
  public synchronized void restore(Object snapshot) {
    committed = new ArrayList<>((List<RecordedCommand>) snapshot);
  }

  private synchronized void record(RecordedCommand command) {
    attempts.add(command);
    committed.add(command);
  }
}
