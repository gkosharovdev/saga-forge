package io.github.gkosharovdev.sagaforge.core.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marker annotation for command classes. A command is dispatched through {@code CommandGateway} to
 * the single {@code @CommandHandler} for its type; saga steps do not return commands.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Command {

  /**
   * How the command reaches its handler; {@link CommandDelivery#IN_UNIT_OF_WORK} unless the type
   * opts into the message store with {@link CommandDelivery#OUTBOX} ({@code
   * specs/007-in-memory-transport} FR-010).
   *
   * @return the delivery of this command type
   */
  CommandDelivery delivery() default CommandDelivery.IN_UNIT_OF_WORK;

  /**
   * The durable retry budget of an outbox command ({@code specs/022-outbox-failure-policy}): at
   * most one {@link RetryPolicy}, allowed only with {@link CommandDelivery#OUTBOX} (scanner rule
   * R34). Empty by default, under which the transport's global attempts and backoff apply. The
   * transport waits by storing a due time, so the total backoff is not limited; a host property for
   * the type overrides the declared values.
   *
   * @return the command type's retry budget, or none
   */
  RetryPolicy[] retry() default {};

  /**
   * The stable name of this command type ({@code specs/024-stable-message-names}): what Saga Forge
   * stores as its message payload type and hashes into its {@code CommandId} and {@code
   * ScheduledCommandId}, decoupled from the Java class. Empty by default, which means the fully
   * qualified class name, so a type that sets no name behaves exactly as before. To move or rename
   * the class safely, set the old fully qualified class name here. 1 to 255 characters, no
   * whitespace or control characters (scanner rule R35); unique among the model's commands and
   * events (rule R36).
   *
   * @return the declared name, or empty for the fully qualified class name
   */
  String name() default "";
}
