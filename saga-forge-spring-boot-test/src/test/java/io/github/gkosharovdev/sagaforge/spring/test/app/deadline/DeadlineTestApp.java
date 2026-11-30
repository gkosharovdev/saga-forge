package io.github.gkosharovdev.sagaforge.spring.test.app.deadline;

import io.github.gkosharovdev.sagaforge.core.annotation.Aggregate;
import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;
import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.annotation.DeadlineExpired;
import io.github.gkosharovdev.sagaforge.core.annotation.DomainEvent;
import io.github.gkosharovdev.sagaforge.core.annotation.EndSaga;
import io.github.gkosharovdev.sagaforge.core.annotation.RetryPolicy;
import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaId;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaStep;
import io.github.gkosharovdev.sagaforge.core.annotation.StartDeadline;
import io.github.gkosharovdev.sagaforge.core.annotation.StartSaga;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.failure.TransientFailure;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Time-based behaviour in the test mode ({@code specs/020-spring-context-tests} T032): a rental
 * waits one hour to be returned, a deposit is charged with retries, and a reminder is scheduled an
 * hour ahead.
 */
@SpringBootApplication
public class DeadlineTestApp {

  @Aggregate
  public static final class Rental {
    @AggregateIdentifier private String rentalId;
  }

  @DomainEvent(aggregate = Rental.class)
  public record RentalStarted(@AggregateIdentifier String rentalId) {}

  @DomainEvent(aggregate = Rental.class)
  public record RentalReturned(@AggregateIdentifier String rentalId) {}

  @DomainEvent(aggregate = Rental.class)
  public record DepositRequested(@AggregateIdentifier String rentalId) {}

  @Command
  public record ChargeDeposit(String rentalId) {}

  @Command(delivery = CommandDelivery.OUTBOX)
  public record SendReminder(String rentalId) {}

  public static final class CardReaderBusy extends RuntimeException implements TransientFailure {
    public CardReaderBusy() {
      super("card reader busy");
    }
  }

  /** Waits one hour for the return; ends either way. */
  @Saga
  public static class RentalSaga {

    @SagaId private String sagaId;

    @StartSaga
    @SagaStep(associationProperty = "rentalId")
    @StartDeadline(name = "window", duration = "PT1H", cancelledBy = "returned")
    public void started(RentalStarted event) {
      // waits for the return
    }

    @EndSaga
    @SagaStep(associationProperty = "rentalId")
    public void returned(RentalReturned event) {
      // returned in time
    }

    @EndSaga
    @DeadlineExpired("window")
    @SagaStep
    public void overdue() {
      // not returned in time
    }
  }

  /** Charges the deposit, retrying a busy card reader. */
  @Saga
  public static class DepositSaga {

    @SagaId private String sagaId;
    private CommandGateway commandGateway;

    @StartSaga
    @EndSaga
    @SagaStep(
        associationProperty = "rentalId",
        retry = @RetryPolicy(maxAttempts = 3, initialBackoffMillis = 1000, multiplier = 2.0))
    public void requested(DepositRequested event) {
      commandGateway.send(new ChargeDeposit(event.rentalId()));
    }
  }

  @Service
  public static class Deposits {

    private final AtomicInteger busy = new AtomicInteger();
    private final AtomicInteger attempts = new AtomicInteger();

    /** The next {@code times} charges find the card reader busy. */
    public void busyFor(int times) {
      busy.set(times);
      attempts.set(0);
    }

    public int attempts() {
      return attempts.get();
    }

    @CommandHandler
    public void charge(ChargeDeposit command) {
      attempts.incrementAndGet();
      if (busy.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
        throw new CardReaderBusy();
      }
    }
  }

  @Service
  public static class Reminders {

    private final List<String> sent = new CopyOnWriteArrayList<>();

    @CommandHandler
    public void send(SendReminder command) {
      sent.add(command.rentalId());
    }

    public List<String> sent() {
      return List.copyOf(sent);
    }
  }

  @Service
  public static class RentalDesk {

    private final ApplicationEventPublisher events;
    private final CommandGateway commands;
    private final Clock clock;

    public RentalDesk(ApplicationEventPublisher events, CommandGateway commands, Clock clock) {
      this.events = events;
      this.commands = commands;
      this.clock = clock;
    }

    @Transactional
    public void rent(String rentalId) {
      events.publishEvent(new RentalStarted(rentalId));
    }

    @Transactional
    public void requestDeposit(String rentalId) {
      events.publishEvent(new DepositRequested(rentalId));
    }

    @Transactional
    public void remindInAnHour(String rentalId) {
      commands.schedule(new SendReminder(rentalId), clock.instant().plus(Duration.ofHours(1)));
    }
  }
}
