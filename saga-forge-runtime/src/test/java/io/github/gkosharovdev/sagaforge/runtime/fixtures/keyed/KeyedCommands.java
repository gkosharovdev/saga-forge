package io.github.gkosharovdev.sagaforge.runtime.fixtures.keyed;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Commands sent with an idempotency key, and their handler (specs/021-sender-command-identity). */
public final class KeyedCommands {

  /** An outbox command. */
  @Command(delivery = CommandDelivery.OUTBOX)
  public record Open(String inquiryId) {}

  /** An immediate command: handled in the sender's unit of work. */
  @Command
  public record Note(String inquiryId) {}

  /** An outbox command that is scheduled. */
  @Command(delivery = CommandDelivery.OUTBOX)
  public record Remind(String inquiryId) {}

  /** One handling: the command and the identity the handler saw. */
  public record Handled(Object command, CommandId commandId) {}

  private final List<Handled> handled = new CopyOnWriteArrayList<>();

  @CommandHandler
  public void open(Open command, CommandId commandId) {
    handled.add(new Handled(command, commandId));
  }

  @CommandHandler
  public void note(Note command, CommandId commandId) {
    handled.add(new Handled(command, commandId));
  }

  @CommandHandler
  public void remind(Remind command, CommandId commandId) {
    handled.add(new Handled(command, commandId));
  }

  public List<Handled> handled() {
    return List.copyOf(handled);
  }
}
