package io.github.gkosharovdev.sagaforge.core.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a class as a saga definition. Only concrete classes (not interfaces or abstract classes)
 * are valid targets. The {@code AnnotationScanner} enforces this constraint at startup.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Saga {

  /**
   * The stable name of this saga type ({@code specs/024-stable-message-names}): what Saga Forge
   * stores as the saga type of its instances, its messages and its outcome and deadline events,
   * decoupled from the Java class. Empty by default, which means the fully qualified class name, so
   * a type that sets no name behaves exactly as before. To move or rename the class safely, set the
   * old fully qualified class name here. 1 to 255 characters, no whitespace or control characters
   * (scanner rule R35); unique among the model's sagas (rule R36).
   *
   * @return the declared name, or empty for the fully qualified class name
   */
  String name() default "";
}
