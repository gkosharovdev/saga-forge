package io.github.gkosharovdev.sagaforge.test;

import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;

/**
 * An outbox command the delivery gave up on, saga-scoped or not ({@code
 * specs/020-spring-context-tests} FR-017a), as a relay would set it aside.
 *
 * @param commandType the command's class
 * @param commandId its identity
 * @param classification {@code FINAL} or {@code EXHAUSTED}
 * @param causeType the class name of the last attempt's exception
 * @param attempts how many times it was delivered
 */
record CommandSetAside(
    Class<?> commandType,
    CommandId commandId,
    FailureClassification classification,
    String causeType,
    int attempts) {

  /**
   * @return the id an operator redelivers or discards it by: its command id's value, as the
   *     transport stores it (023)
   */
  String messageId() {
    return commandId.value();
  }

  String describe() {
    return commandType.getSimpleName()
        + " ("
        + classification
        + ", cause "
        + causeType
        + ", after "
        + attempts
        + (attempts == 1 ? " attempt)" : " attempts)");
  }
}
