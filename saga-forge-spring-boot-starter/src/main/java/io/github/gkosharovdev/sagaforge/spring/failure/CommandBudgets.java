package io.github.gkosharovdev.sagaforge.spring.failure;

import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.RetryPolicy;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.transport.inmemory.CommandRetrySettings;
import java.lang.reflect.Executable;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * The outbox commands of a saga model and the retry budget each one runs with ({@code
 * specs/022-outbox-failure-policy} contracts/command-retry-budget.md, starter-integration.md S6),
 * for startup checks and the {@code sagaforge} endpoint. Commands are not collected into the model;
 * they are found as parameter types of the model's handler hosts.
 */
public final class CommandBudgets {

  private CommandBudgets() {}

  /**
   * @return the class names of the outbox commands the handlers in {@code model} take, sorted
   */
  public static SortedSet<String> outboxCommands(
      Collection<Class<?>> model, DomainTypes domainTypes) {
    SortedSet<String> names = new TreeSet<>();
    model.stream()
        .flatMap(CommandBudgets::parameterTypes)
        .filter(domainTypes::isCommand)
        .filter(type -> domainTypes.delivery(type) == CommandDelivery.OUTBOX)
        .forEach(type -> names.add(type.getName()));
    return names;
  }

  /**
   * The budgets that differ from the global settings: each command with a property entry ({@code
   * origin} {@code property}) or a declared {@code @Command(retry)} ({@code origin} {@code
   * annotation}), with the attempts it runs with.
   *
   * @param globalMaxAttempts the transport's global {@code max-attempts}
   */
  public static Map<String, Object> describe(
      Collection<Class<?>> model,
      DomainTypes domainTypes,
      Map<String, CommandRetrySettings> properties,
      int globalMaxAttempts) {
    Map<String, Object> view = new LinkedHashMap<>();
    model.stream()
        .flatMap(CommandBudgets::parameterTypes)
        .filter(domainTypes::isCommand)
        .filter(type -> domainTypes.delivery(type) == CommandDelivery.OUTBOX)
        .distinct()
        .sorted((a, b) -> a.getName().compareTo(b.getName()))
        .forEach(
            type -> {
              List<RetryPolicy> declared = domainTypes.commandRetry(type);
              CommandRetrySettings property = properties.get(type.getName());
              if (property == null && declared.isEmpty()) {
                return;
              }
              int attempts =
                  property != null && property.maxAttempts() != null
                      ? property.maxAttempts()
                      : declared.isEmpty() ? globalMaxAttempts : declared.get(0).maxAttempts();
              Map<String, Object> budget = new LinkedHashMap<>();
              budget.put("maxAttempts", attempts);
              budget.put("origin", property != null ? "property" : "annotation");
              view.put(type.getName(), budget);
            });
    return view;
  }

  private static Stream<Class<?>> parameterTypes(Class<?> host) {
    return Stream.concat(
            Arrays.stream(host.getDeclaredMethods()).map(Executable.class::cast),
            Arrays.stream(host.getDeclaredConstructors()))
        .flatMap(executable -> Arrays.stream(executable.getParameterTypes()));
  }
}
