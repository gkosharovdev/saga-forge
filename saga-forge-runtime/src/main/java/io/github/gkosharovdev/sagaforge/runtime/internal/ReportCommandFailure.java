package io.github.gkosharovdev.sagaforge.runtime.internal;

import io.github.gkosharovdev.sagaforge.core.command.CommandFailed;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailure;
import io.github.gkosharovdev.sagaforge.core.spi.LocalTransaction;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The reaction to an outbox command no saga sent that failed for good
 * (specs/022-outbox-failure-policy contracts/command-failed-event.md F2): a standalone {@link
 * UnitOfWork.Work} that runs the transport's set-aside in its transaction and, when {@code
 * CommandFailed} events are on, announces one, so the outbox stores the event in the same
 * transaction (Property 53). It returns the announced event, if any.
 *
 * <p>Not thread-safe: confined to the thread that runs the unit of work.
 */
final class ReportCommandFailure implements UnitOfWork.Work<Optional<CommandFailed>, Void> {

  private final CommandFailure report;
  private final Consumer<LocalTransaction> setAside;

  /**
   * @param report a report whose command no saga sent
   * @param setAside the transport's set-aside, run once with this unit of work's transaction
   * @throws IllegalArgumentException if an argument is {@code null} or the report is saga-scoped
   */
  ReportCommandFailure(CommandFailure report, Consumer<LocalTransaction> setAside) {
    if (report == null || setAside == null) {
      throw new IllegalArgumentException("report and setAside must not be null");
    }
    if (report.sagaScoped()) {
      throw new IllegalArgumentException(
          "A saga sent " + report.commandId() + "; its instance reacts to the report");
    }
    this.report = report;
    this.setAside = setAside;
  }

  @Override
  public Optional<CommandFailed> perform(WorkContext context) {
    setAside.accept(context.transaction());
    if (!context.settings().commandFailedEvents()) {
      return Optional.empty();
    }
    CommandFailed event = CommandFailed.of(report, context.settings().sources().now());
    context.announce(event);
    return Optional.of(event);
  }
}
