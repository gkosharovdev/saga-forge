package io.github.gkosharovdev.sagaforge.core.command;

import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * The idempotency identity of one dispatched command ({@code specs/005-step-retry} FR-001 to
 * FR-003).
 *
 * <p>For a command sent from a saga step, the identity is a pure function of the saga instance, the
 * step, the command type and the command's position among commands of that type sent by that step
 * run: it is the same in every attempt, every redelivery and every process. {@link #value()} is a
 * name-based UUID over those four components, short enough to pass to an outside system as its
 * idempotency key. A {@code @CommandHandler} receives it by declaring a {@code CommandId}
 * parameter.
 *
 * <p>A command sent with an {@link IdempotencyKey} gets a {@linkplain #keyed(Class, IdempotencyKey)
 * keyed} identity ({@code specs/021-sender-command-identity}): its value is a pure function of the
 * command type and the key, whoever sends it. Sent from a saga step, a keyed identity also carries
 * the step's scope ({@link #inStep(String, String, int)}), with the keyed value unchanged.
 *
 * <p>A command sent outside a saga step with no key gets an {@linkplain #unscoped(String) unscoped}
 * identity: a random value that carries no guarantee.
 *
 * <p>The canonical constructor throws {@link IllegalArgumentException} if a component violates the
 * rules above.
 *
 * @param sagaId the saga instance; non-blank if {@code sagaScoped}, otherwise {@code null}
 * @param stepName the step that sent the command; non-blank if {@code sagaScoped}, otherwise {@code
 *     null}
 * @param commandType the command type's stable name: its {@code @Command(name = ...)}, else its
 *     fully qualified class name ({@code specs/024-stable-message-names}); non-blank
 * @param ordinal 1-based position among commands of {@code commandType} sent by that step run if
 *     {@code sagaScoped}, otherwise 0
 * @param value the identity value; non-blank
 * @param sagaScoped whether the command was sent from a saga step
 * @param keyed whether {@code value} was derived from the sender's {@link IdempotencyKey}
 */
public record CommandId(
    String sagaId,
    String stepName,
    String commandType,
    int ordinal,
    String value,
    boolean sagaScoped,
    boolean keyed) {

  /**
   * The namespace keyed values are hashed in. It starts with {@code 0xFF}, a byte no UTF-8 text
   * contains, so no keyed name can equal the UTF-8 name a saga-position value is hashed from.
   */
  private static final byte[] KEYED_NAMESPACE = {
    (byte) 0xFF, 's', 'a', 'g', 'a', 'f', 'o', 'r', 'g', 'e', '-', 'k', 'e', 'y', 'e', 'd'
  };

  /** Validates the components. */
  public CommandId {
    requireNonBlank(commandType, "commandType");
    requireNonBlank(value, "value");
    if (sagaScoped) {
      requireNonBlank(sagaId, "sagaId");
      requireNonBlank(stepName, "stepName");
      if (ordinal < 1) {
        throw new IllegalArgumentException(
            "ordinal must be at least 1 for a saga-scoped command, but is " + ordinal);
      }
    } else if (sagaId != null || stepName != null || ordinal != 0) {
      throw new IllegalArgumentException(
          "an unscoped command identity has no sagaId, no stepName and ordinal 0");
    }
  }

  /**
   * An identity that was not derived from a key ({@code keyed} is {@code false}), as before {@code
   * specs/021-sender-command-identity}.
   *
   * @param sagaId the saga instance; non-blank if {@code sagaScoped}, otherwise {@code null}
   * @param stepName the step that sent the command; non-blank if {@code sagaScoped}, otherwise
   *     {@code null}
   * @param commandType the command type's stored name: its {@code @Command(name)}, or the fully
   *     qualified class name when it sets none; non-blank
   * @param ordinal 1-based position if {@code sagaScoped}, otherwise 0
   * @param value the identity value; non-blank
   * @param sagaScoped whether the command was sent from a saga step
   */
  public CommandId(
      String sagaId,
      String stepName,
      String commandType,
      int ordinal,
      String value,
      boolean sagaScoped) {
    this(sagaId, stepName, commandType, ordinal, value, sagaScoped, false);
  }

  /**
   * @param sagaId the saga instance; non-blank
   * @param stepName the step that sends the command; non-blank
   * @param commandType the command type's stored name: its {@code @Command(name)}, or the fully
   *     qualified class name when it sets none; non-blank
   * @param ordinal 1-based position among commands of that type sent by that step run
   * @return the deterministic identity of that command
   * @throws IllegalArgumentException if an argument is blank or {@code ordinal < 1}
   */
  public static CommandId of(String sagaId, String stepName, String commandType, int ordinal) {
    return of(sagaId, stepName, commandType, ordinal, null);
  }

  /**
   * The identity of a command sent by one occurrence of a step that can run more than once for an
   * instance: a {@code @DeadlineExpired} step runs once per deadline it handles ({@code
   * specs/017-saga-deadlines}), and its {@code occurrence} is that deadline's id. Retries of the
   * same occurrence get the same identity; another occurrence gets another one.
   *
   * @param sagaId the saga instance; non-blank
   * @param stepName the step that sends the command; non-blank
   * @param commandType the command type's stored name: its {@code @Command(name)}, or the fully
   *     qualified class name when it sets none; non-blank
   * @param ordinal 1-based position among commands of that type sent by that step run
   * @param occurrence which run of the step this is; {@code null} for a step that runs at most
   *     once, giving the identity of {@link #of(String, String, String, int)}
   * @return the deterministic identity of that command
   * @throws IllegalArgumentException if an argument other than {@code occurrence} is blank or
   *     {@code ordinal < 1}
   */
  public static CommandId of(
      String sagaId, String stepName, String commandType, int ordinal, String occurrence) {
    requireNonBlank(sagaId, "sagaId");
    requireNonBlank(stepName, "stepName");
    requireNonBlank(commandType, "commandType");
    String name =
        sagaId
            + '\0'
            + stepName
            + '\0'
            + commandType
            + '\0'
            + ordinal
            + (occurrence == null ? "" : "\0" + occurrence);
    String value = UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)).toString();
    return new CommandId(sagaId, stepName, commandType, ordinal, value, true);
  }

  /**
   * @param commandType the command type's stored name: its {@code @Command(name)}, or the fully
   *     qualified class name when it sets none; non-blank
   * @return a fresh random identity for a command sent outside a saga step
   * @throws IllegalArgumentException if {@code commandType} is blank
   */
  public static CommandId unscoped(String commandType) {
    return new CommandId(null, null, commandType, 0, UUID.randomUUID().toString(), false);
  }

  /**
   * The identity of a command sent with a key, from outside a saga step ({@code
   * specs/021-sender-command-identity}). The value is the same for the same command type and key in
   * every process and release; the format is stable because stored message ids and outside systems'
   * idempotency keys depend on it:
   *
   * <pre>
   * name  = utf8(commandName) 0x00 ( decimal(len(utf8(part))) ':' utf8(part) )*
   * value = UUID.nameUUIDFromBytes(namespace ++ name)    (a version 3 UUID, lower case)
   * </pre>
   *
   * <p>where {@code namespace} is the 16 bytes {@code 0xFF} followed by the ASCII text {@code
   * sagaforge-keyed}. Length prefixes keep the part list unambiguous, and the namespace keeps keyed
   * values apart from saga-position values ({@link #of(String, String, String, int)}). {@code
   * commandName} is the type's stable name ({@code specs/024-stable-message-names}): its declared
   * {@code @Command(name = ...)}, else its fully qualified class name, so the value survives a move
   * of the class that keeps the old class name as its name.
   *
   * @param commandType the command's class; non-null
   * @param key the sender's key; non-null
   * @return the unscoped keyed identity
   * @throws IllegalArgumentException if an argument is {@code null}
   */
  public static CommandId keyed(Class<?> commandType, IdempotencyKey key) {
    if (commandType == null) {
      throw new IllegalArgumentException("commandType must not be null");
    }
    if (key == null) {
      throw new IllegalArgumentException("key must not be null");
    }
    String commandName = DomainTypes.builtIn().messageName(commandType);
    ByteArrayOutputStream name = new ByteArrayOutputStream();
    name.writeBytes(KEYED_NAMESPACE);
    name.writeBytes(commandName.getBytes(StandardCharsets.UTF_8));
    name.write(0);
    for (String part : key.parts()) {
      byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
      name.writeBytes(Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII));
      name.write(':');
      name.writeBytes(bytes);
    }
    String value = UUID.nameUUIDFromBytes(name.toByteArray()).toString();
    return new CommandId(null, null, commandName, 0, value, false, true);
  }

  /**
   * This keyed identity sent from a saga step: the same value, with the step's scope added, so a
   * failure of the command is reported to that saga as for any command its step sends.
   *
   * @param sagaId the saga instance; non-blank
   * @param stepName the step that sends the command; non-blank
   * @param ordinal 1-based position among commands of this type sent by that step run
   * @return a saga-scoped keyed identity with this value
   * @throws IllegalStateException if this identity is not keyed or is already saga-scoped
   * @throws IllegalArgumentException if an argument is blank or {@code ordinal < 1}
   */
  public CommandId inStep(String sagaId, String stepName, int ordinal) {
    if (!keyed || sagaScoped) {
      throw new IllegalStateException(
          "only an unscoped keyed command identity can be placed in a step, but "
              + value
              + " is "
              + (keyed ? "already saga-scoped" : "not keyed"));
    }
    return new CommandId(sagaId, stepName, commandType, ordinal, value, true, true);
  }

  /**
   * @return {@link #value()}
   */
  @Override
  public String toString() {
    return value;
  }

  private static void requireNonBlank(String text, String name) {
    if (text == null || text.isBlank()) {
      throw new IllegalArgumentException(name + " must not be null or blank");
    }
  }
}
