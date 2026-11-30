package io.github.gkosharovdev.sagaforge.test;

import io.github.gkosharovdev.sagaforge.core.spi.HandlingReport;
import java.util.ArrayList;
import java.util.List;

/**
 * What the deliveries of one {@code given}, {@code when} or {@code whenInvoking} caused: the
 * handling reports, the failed attempts of outbox commands and the commands given up on. Deliveries
 * on any thread report into the recording that is open while they run.
 */
final class Recording {

  private final List<HandlingReport> reports = new ArrayList<>();
  private final List<RuntimeException> commandFailures = new ArrayList<>();
  private final List<CommandSetAside> setAside = new ArrayList<>();

  synchronized void report(HandlingReport report) {
    reports.add(report);
  }

  synchronized void commandFailed(RuntimeException failure) {
    commandFailures.add(failure);
  }

  synchronized void setAside(CommandSetAside command) {
    setAside.add(command);
  }

  synchronized List<HandlingReport> reports() {
    return List.copyOf(reports);
  }

  synchronized List<RuntimeException> commandFailures() {
    return List.copyOf(commandFailures);
  }

  synchronized List<CommandSetAside> setAside() {
    return List.copyOf(setAside);
  }
}
