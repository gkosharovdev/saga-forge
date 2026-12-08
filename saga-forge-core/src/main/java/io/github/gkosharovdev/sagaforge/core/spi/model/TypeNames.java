package io.github.gkosharovdev.sagaforge.core.spi.model;

import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import java.util.Optional;

/**
 * The rules for the stable names of sagas, commands and domain events ({@code
 * specs/024-stable-message-names}): a declared name replaces the fully qualified class name
 * wherever Saga Forge stores a type, so a class can move or be renamed without breaking stored rows
 * and computed ids.
 *
 * <p>A message type's name comes from {@link DomainTypes#messageName(Class)}; a saga type's from
 * {@link #ofSaga(Class)}.
 */
public final class TypeNames {

  /** The longest name allowed (rule R35). */
  public static final int MAX_LENGTH = 255;

  private TypeNames() {}

  /**
   * The stable name of a saga type: its {@code @Saga(name = ...)}, else its fully qualified class
   * name. Stored as {@code SagaInstance.sagaType} and carried by its messages, deadlines and
   * outcome events.
   *
   * @param sagaType any class; one without {@code @Saga} gets its class name
   * @return the saga type's name
   * @throws IllegalArgumentException if {@code sagaType} is null
   */
  public static String ofSaga(Class<?> sagaType) {
    if (sagaType == null) {
      throw new IllegalArgumentException("sagaType must not be null");
    }
    Saga saga = sagaType.getAnnotation(Saga.class);
    return saga == null || saga.name().isEmpty() ? sagaType.getName() : saga.name();
  }

  /**
   * Checks a declared name against rule R35: 1 to {@value #MAX_LENGTH} characters, none of them
   * whitespace or an ISO control character.
   *
   * @param name the declared name
   * @return why the name is invalid, or empty if it is valid
   */
  public static Optional<String> violation(String name) {
    if (name == null || name.isEmpty()) {
      return Optional.of("a name must not be empty");
    }
    if (name.length() > MAX_LENGTH) {
      return Optional.of(
          "a name has at most " + MAX_LENGTH + " characters, but has " + name.length());
    }
    for (int i = 0; i < name.length(); i++) {
      char c = name.charAt(i);
      if (Character.isWhitespace(c) || Character.isISOControl(c)) {
        return Optional.of("a name must not contain whitespace or control characters");
      }
    }
    return Optional.empty();
  }
}
