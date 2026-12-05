package io.github.gkosharovdev.sagaforge.example.spring;

import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.example.spring.commands.RequestReviewCommand;
import io.github.gkosharovdev.sagaforge.example.spring.commands.SendReceiptCommand;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.stereotype.Service;

/**
 * Mails customers. A stand-in for a mail service: it notes each mail instead of sending it, and has
 * no deduplication of its own, because {@link ReceiptPolicy} sends each command with a key.
 */
@Service
public class CustomerNotifications {

  private final List<String> receipts = new CopyOnWriteArrayList<>();
  private final List<String> reviewRequests = new CopyOnWriteArrayList<>();

  @CommandHandler
  public void handle(SendReceiptCommand command) {
    receipts.add(command.orderId());
  }

  @CommandHandler
  public void handle(RequestReviewCommand command) {
    reviewRequests.add(command.orderId());
  }

  /**
   * @return the orders whose receipt was mailed, in mailing order
   */
  public List<String> receipts() {
    return List.copyOf(receipts);
  }

  /**
   * @return the orders whose review was requested, in request order
   */
  public List<String> reviewRequests() {
    return List.copyOf(reviewRequests);
  }
}
