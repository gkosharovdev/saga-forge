package io.github.gkosharovdev.sagaforge.example.spring;

import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import io.github.gkosharovdev.sagaforge.example.spring.commands.RequestReviewCommand;
import io.github.gkosharovdev.sagaforge.example.spring.commands.SendReceiptCommand;
import io.github.gkosharovdev.sagaforge.example.spring.events.OrderCompletedEvent;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * A policy: when an order completes, mail its receipt and, a week later, ask for a review. The
 * listener runs after the order's unit of work committed, in a transaction of its own, the shape of
 * Spring Modulith's {@code @ApplicationModuleListener}; such a listener may run again for the same
 * event. Both commands are sent with a key made from the order id, so a repeated run stores nothing
 * new and {@link CustomerNotifications} mails once, with no deduplication of its own.
 */
@Component
public class ReceiptPolicy {

  /** How long after completion the review is requested. */
  public static final Duration REVIEW_DELAY = Duration.ofDays(7);

  private final CommandGateway commands;
  private final Clock clock;

  public ReceiptPolicy(CommandGateway commands, ObjectProvider<Clock> clock) {
    this.commands = commands;
    this.clock = clock.getIfUnique(Clock::systemUTC);
  }

  @TransactionalEventListener
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void on(OrderCompletedEvent event) {
    String orderId = event.orderId();
    commands.send(new SendReceiptCommand(orderId), IdempotencyKey.of("receipt", orderId));
    commands.schedule(
        new RequestReviewCommand(orderId),
        clock.instant().plus(REVIEW_DELAY),
        IdempotencyKey.of("review", orderId));
  }
}
