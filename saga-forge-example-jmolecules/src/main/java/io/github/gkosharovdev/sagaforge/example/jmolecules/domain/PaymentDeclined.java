package io.github.gkosharovdev.sagaforge.example.jmolecules.domain;

/**
 * The payment provider declined the charge: a business rejection, never worth retrying. The domain
 * cannot implement Saga Forge's {@code FinalFailure} marker, so the application classifies it final
 * with {@code saga-forge.failures.final-types} ({@code specs/022-outbox-failure-policy} US1).
 */
public final class PaymentDeclined extends RuntimeException {

  public PaymentDeclined(String message) {
    super(message);
  }
}
