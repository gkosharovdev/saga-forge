package io.github.gkosharovdev.sagaforge.core.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a domain event class: a fact about one aggregate. The scanner validates that
 * {@code @SagaStep} method parameters are annotated with this. Every domain event names the
 * {@code @Aggregate} type it is about via {@link #aggregate()} and carries exactly one
 * {@code @AggregateIdentifier} field holding that aggregate's identity.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface DomainEvent {

  /**
   * The {@code @Aggregate} type this event is about. Required; the event also carries exactly one
   * {@code @AggregateIdentifier} field.
   */
  Class<?> aggregate();

  /**
   * The stable name of this domain event type ({@code specs/024-stable-message-names}): what Saga
   * Forge stores as its message payload type, decoupled from the Java class. Empty by default,
   * which means the fully qualified class name, so a type that sets no name behaves exactly as
   * before. To move or rename the class safely, set the old fully qualified class name here. 1 to
   * 255 characters, no whitespace or control characters (scanner rule R35); unique among the
   * model's commands and events (rule R36).
   *
   * @return the declared name, or empty for the fully qualified class name
   */
  String name() default "";
}
