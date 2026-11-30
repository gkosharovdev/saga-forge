package io.github.gkosharovdev.sagaforge.spring.test.app.order;

import io.github.gkosharovdev.sagaforge.core.annotation.Aggregate;
import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;
import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.annotation.DomainEvent;
import io.github.gkosharovdev.sagaforge.core.annotation.EndSaga;
import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaId;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaStep;
import io.github.gkosharovdev.sagaforge.core.annotation.StartSaga;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.event.DomainEvents;
import io.github.gkosharovdev.sagaforge.core.failure.FinalFailure;
import io.github.gkosharovdev.sagaforge.core.failure.TransientFailure;
import io.github.gkosharovdev.sagaforge.core.lifecycle.SagaContext;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The test mode's own application ({@code specs/020-spring-context-tests} T019): {@code OrderSaga}
 * starts on {@code OrderPlaced}, charges the card through {@link Payments} (an immediate command)
 * and ends on the {@code CardCharged} it records. {@link OrderService} places orders inside a
 * transaction and publishes through Spring's {@code ApplicationEventPublisher}. No data source.
 */
@SpringBootApplication
public class OrderTestApp {

  @Aggregate
  public static final class ShopOrder {
    @AggregateIdentifier private String orderId;
  }

  @DomainEvent(aggregate = ShopOrder.class)
  public record OrderPlaced(@AggregateIdentifier String orderId) {}

  @DomainEvent(aggregate = ShopOrder.class)
  public record CardCharged(@AggregateIdentifier String orderId) {}

  @Command
  public record ChargeCard(String orderId) {}

  /** Sent outside any saga, through the outbox. */
  @Command(delivery = CommandDelivery.OUTBOX)
  public record SendReceipt(String orderId) {}

  /** Sent outside any saga and handled at once, in the sender's transaction. */
  @Command
  public record AuditOrder(String orderId) {}

  public static final class MailDown extends RuntimeException implements TransientFailure {
    public MailDown() {
      super("mail server down");
    }
  }

  public static final class MailRejected extends RuntimeException implements FinalFailure {
    public MailRejected() {
      super("mail rejected");
    }
  }

  @Saga
  public static class OrderSaga {

    @SagaId private String sagaId;
    private CommandGateway commandGateway;
    private SagaContext context;

    @StartSaga
    @SagaStep(associationProperty = "orderId")
    public void placed(OrderPlaced event) {
      context.putState("orderId", event.orderId());
      commandGateway.send(new ChargeCard(event.orderId()));
    }

    @EndSaga
    @SagaStep(associationProperty = "orderId")
    public void charged(CardCharged event) {
      // Terminal step.
    }
  }

  @Service
  public static class Payments {

    private final List<String> charged = new CopyOnWriteArrayList<>();
    private final List<String> transactionNames = new CopyOnWriteArrayList<>();

    @CommandHandler
    public void charge(ChargeCard command) {
      charged.add(command.orderId());
      transactionNames.add(
          String.valueOf(TransactionSynchronizationManager.getCurrentTransactionName()));
      DomainEvents.record(new CardCharged(command.orderId()));
    }

    public List<String> charged() {
      return List.copyOf(charged);
    }

    /** The name of the Spring transaction each charge ran in. */
    public List<String> transactionNames() {
      return List.copyOf(transactionNames);
    }
  }

  /** Sends receipts; fails the next {@code failures} sends with {@code failure}. */
  @Service
  public static class Receipts {

    private final List<String> sent = new CopyOnWriteArrayList<>();
    private final AtomicInteger attempts = new AtomicInteger();
    private volatile int failures;
    private volatile boolean finalFailure;

    @CommandHandler
    public void send(SendReceipt command) {
      attempts.incrementAndGet();
      if (failures > 0) {
        failures--;
        throw finalFailure ? new MailRejected() : new MailDown();
      }
      sent.add(command.orderId());
    }

    @CommandHandler
    public void audit(AuditOrder command) {
      throw new IllegalStateException("audit refused " + command.orderId());
    }

    public void failNext(int times, boolean asFinal) {
      this.failures = times;
      this.finalFailure = asFinal;
      attempts.set(0);
    }

    public List<String> sent() {
      return List.copyOf(sent);
    }

    public int attempts() {
      return attempts.get();
    }
  }

  /** An application listener that refuses orders whose id starts with "refused". */
  @org.springframework.stereotype.Component
  public static class Vetting {

    @org.springframework.context.event.EventListener
    public void on(OrderPlaced event) {
      if (event.orderId().startsWith("refused")) {
        throw new IllegalArgumentException("vetting refused " + event.orderId());
      }
    }
  }

  @Service
  public static class OrderService {

    private final ApplicationEventPublisher events;
    private final CommandGateway commands;

    public OrderService(ApplicationEventPublisher events, CommandGateway commands) {
      this.events = events;
      this.commands = commands;
    }

    @Transactional
    public void place(String orderId) {
      events.publishEvent(new OrderPlaced(orderId));
    }

    @Transactional
    public void placeAndFail(String orderId) {
      events.publishEvent(new OrderPlaced(orderId));
      throw new IllegalStateException("order " + orderId + " refused");
    }

    /** Places outside any transaction. */
    public void placeWithoutTransaction(String orderId) {
      events.publishEvent(new OrderPlaced(orderId));
    }

    @Transactional
    public void sendReceipt(String orderId, Runnable beforeCommit) {
      commands.send(new SendReceipt(orderId));
      beforeCommit.run();
    }

    /** Sends a failing immediate command, catches its failure and returns normally. */
    @Transactional
    public void auditQuietly(String orderId) {
      events.publishEvent(new OrderPlaced(orderId));
      try {
        commands.send(new AuditOrder(orderId));
      } catch (RuntimeException ignored) {
        // The application swallows the failure; the transaction is rollback-only all the same.
      }
    }
  }
}
