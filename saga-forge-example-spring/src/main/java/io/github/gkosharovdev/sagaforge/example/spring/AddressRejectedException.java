package io.github.gkosharovdev.sagaforge.example.spring;

/**
 * The mail service refused the customer's address. Trying again cannot help; the application lists
 * it in {@code saga-forge.failures.final-types}, so it implements no Saga Forge type.
 */
public class AddressRejectedException extends RuntimeException {

  public AddressRejectedException(String message) {
    super(message);
  }
}
