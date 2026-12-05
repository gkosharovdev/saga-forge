package io.github.gkosharovdev.sagaforge.example.spring;

/**
 * The mail service could not be reached. Worth trying again: {@link
 * io.github.gkosharovdev.sagaforge.example.spring.commands.SendReceiptCommand} lists it in its
 * retry budget's {@code retryOn}.
 */
public class MailboxUnavailableException extends RuntimeException {

  public MailboxUnavailableException(String message) {
    super(message);
  }
}
