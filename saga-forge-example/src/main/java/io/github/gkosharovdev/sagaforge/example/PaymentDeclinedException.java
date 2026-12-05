package io.github.gkosharovdev.sagaforge.example;

/**
 * The payment provider refused the charge. Trying again cannot help, but the exception implements
 * no Saga Forge type: an application names it final through a failure classifier, such as {@code
 * ExceptionTypeClassifier.builder().finalOn(PaymentDeclinedException.class)}.
 */
public class PaymentDeclinedException extends RuntimeException {

  public PaymentDeclinedException(String message) {
    super(message);
  }
}
