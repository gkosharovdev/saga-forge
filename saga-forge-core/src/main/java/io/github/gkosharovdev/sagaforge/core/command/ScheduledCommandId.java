package io.github.gkosharovdev.sagaforge.core.command;

/**
 * The handle of a command stored by {@link CommandGateway#schedule(Object, java.time.Instant)},
 * used to {@linkplain CommandGateway#cancel(ScheduledCommandId) cancel} it ({@code
 * specs/017-saga-deadlines} FR-007). Its value is the id of the stored message.
 *
 * <p>The canonical constructor throws {@link IllegalArgumentException} if {@code value} is {@code
 * null} or blank.
 *
 * @param value the stored message's id
 */
public record ScheduledCommandId(String value) {

  /** Validates {@code value}. */
  public ScheduledCommandId {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("value must not be blank");
    }
  }

  /**
   * The handle of a command scheduled with {@link CommandGateway#schedule(Object,
   * java.time.Instant, IdempotencyKey)}, computed from its type and key, so a sender can
   * {@linkplain CommandGateway#reschedule(ScheduledCommandId, java.time.Instant) reschedule} or
   * {@linkplain CommandGateway#cancel(ScheduledCommandId) cancel} it without keeping the returned
   * handle ({@code specs/021-sender-command-identity}). The handle depends on the type's stable
   * name, not its class ({@code specs/024-stable-message-names}): a class moved with its old class
   * name as {@code @Command(name = ...)} computes the handle it had before the move.
   *
   * @param commandType the command's class; non-null
   * @param key the key it was scheduled with; non-null
   * @return a handle whose value is {@code CommandId.keyed(commandType, key).value()}
   * @throws IllegalArgumentException if an argument is {@code null}
   */
  public static ScheduledCommandId of(Class<?> commandType, IdempotencyKey key) {
    return new ScheduledCommandId(CommandId.keyed(commandType, key).value());
  }

  @Override
  public String toString() {
    return value;
  }
}
