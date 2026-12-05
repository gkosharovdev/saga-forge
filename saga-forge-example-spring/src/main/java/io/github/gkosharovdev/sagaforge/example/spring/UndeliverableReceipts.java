package io.github.gkosharovdev.sagaforge.example.spring;

import io.github.gkosharovdev.sagaforge.core.command.CommandFailed;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.example.spring.commands.SendReceiptCommand;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * A policy: a receipt the outbox gave up on is noted for the support team. No saga sent {@link
 * SendReceiptCommand}, so no saga compensates; Saga Forge announces the failure as a {@link
 * CommandFailed} event instead. Its {@code commandId} is the keyed id {@link ReceiptPolicy} sent
 * the command with, so the support team can tell which order it was.
 */
@Component
public class UndeliverableReceipts {

  private final List<CommandFailed> failures = new CopyOnWriteArrayList<>();

  @EventListener
  public void on(CommandFailed failure) {
    if (failure.commandType().equals(SendReceiptCommand.class.getName())) {
      failures.add(failure);
    }
  }

  /**
   * @return the receipts given up on, in order
   */
  public List<CommandFailed> failures() {
    return List.copyOf(failures);
  }

  /**
   * @return whether the outbox gave up on a receipt because trying again could not help
   */
  public boolean anyFinal() {
    return failures.stream().anyMatch(f -> f.classification() == FailureClassification.FINAL);
  }
}
