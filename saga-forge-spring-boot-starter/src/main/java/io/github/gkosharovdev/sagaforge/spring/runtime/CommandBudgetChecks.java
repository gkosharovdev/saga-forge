package io.github.gkosharovdev.sagaforge.spring.runtime;

import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.spring.SagaForgeConfigurationException;
import io.github.gkosharovdev.sagaforge.spring.failure.CommandBudgets;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * Checks the keys of {@code saga-forge.transport.commands} against the collected model ({@code
 * specs/022-outbox-failure-policy} contracts/command-retry-budget.md "Starter validation"): each
 * must name an outbox command a handler of the model takes, so a misspelt key fails startup instead
 * of being ignored.
 */
final class CommandBudgetChecks {

  private CommandBudgetChecks() {}

  static void verify(Collection<String> keys, List<Class<?>> model, DomainTypes domainTypes) {
    if (keys.isEmpty()) {
      return;
    }
    Set<String> outboxCommands = CommandBudgets.outboxCommands(model, domainTypes);
    for (String key : keys) {
      if (!outboxCommands.contains(key)) {
        throw new SagaForgeConfigurationException(
            "saga-forge.transport.commands[" + key + "] names no outbox command of the saga model.",
            "Use the fully qualified class name of a @Command(delivery = OUTBOX) type the"
                + " application registers"
                + (outboxCommands.isEmpty()
                    ? "; the model has none."
                    : ", one of " + outboxCommands + "."));
      }
    }
  }
}
