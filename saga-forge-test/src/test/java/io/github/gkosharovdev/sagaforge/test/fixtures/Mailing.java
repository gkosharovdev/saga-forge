package io.github.gkosharovdev.sagaforge.test.fixtures;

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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A two-step model for the infrastructure's own tests ({@code specs/020-spring-context-tests}):
 * {@code MailingSaga} starts on {@code SignedUp}, sends {@code SendWelcome} through the outbox, and
 * ends on the {@code WelcomeSent} the {@link Mailer} records. A {@code Mailer} built with {@code
 * failing} rejects every mail with a {@link FinalFailure}.
 */
public final class Mailing {

  private Mailing() {}

  /** The user the mails are about. */
  @Aggregate
  public static final class Account {

    @AggregateIdentifier private String userId;
  }

  @DomainEvent(aggregate = Account.class)
  public record SignedUp(@AggregateIdentifier String userId) {}

  @DomainEvent(aggregate = Account.class)
  public record WelcomeSent(@AggregateIdentifier String userId) {}

  @Command(delivery = CommandDelivery.OUTBOX)
  public record SendWelcome(String userId) {}

  /** The mail server refused the mail for good. */
  public static final class MailRejected extends RuntimeException implements FinalFailure {

    public MailRejected() {
      super("mail rejected");
    }
  }

  /** Sends mails and records that it did. */
  public static final class Mailer {

    private final boolean failing;
    private final List<SendWelcome> sent = new CopyOnWriteArrayList<>();

    public Mailer(boolean failing) {
      this.failing = failing;
    }

    @CommandHandler
    public void handle(SendWelcome command) {
      if (failing) {
        throw new MailRejected();
      }
      sent.add(command);
      DomainEvents.record(new WelcomeSent(command.userId()));
    }

    public List<SendWelcome> sent() {
      return List.copyOf(sent);
    }
  }

  @Saga
  public static final class MailingSaga {

    @SagaId private String sagaId;

    private CommandGateway commandGateway;

    @StartSaga
    @SagaStep(associationProperty = "userId")
    public void signedUp(SignedUp event) {
      commandGateway.send(new SendWelcome(event.userId()));
    }

    @EndSaga
    @SagaStep(associationProperty = "userId")
    public void welcomed(WelcomeSent event) {
      // Terminal step.
    }
  }
}
