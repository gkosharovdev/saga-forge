package io.github.gkosharovdev.sagaforge.runtime.fixtures.associations;

import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.event.DomainEvents;
import java.util.ArrayList;
import java.util.List;

/** Handles the reopen saga's commands and records what it cancelled. */
public final class ReopenService {

  private final List<String> cancelled = new ArrayList<>();

  @CommandHandler
  public void handle(PrepareReopen command) {
    DomainEvents.record(new ReopenPrepared(command.bookingId(), command.changeRequestId()));
  }

  @CommandHandler
  public void handle(CancelReopen command) {
    cancelled.add(command.changeRequestId());
  }

  public List<String> cancelled() {
    return List.copyOf(cancelled);
  }
}
