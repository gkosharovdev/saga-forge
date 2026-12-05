package io.github.gkosharovdev.sagaforge.test.fixtures;

import io.github.gkosharovdev.sagaforge.core.annotation.Aggregate;
import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;
import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.annotation.DomainEvent;
import io.github.gkosharovdev.sagaforge.core.annotation.EndSaga;
import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaCompensation;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaId;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaStep;
import io.github.gkosharovdev.sagaforge.core.annotation.StartSaga;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import io.github.gkosharovdev.sagaforge.core.failure.FinalFailure;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Keyed commands for the fixture's own tests ({@code specs/021-sender-command-identity}
 * contracts/fixture-and-spring-test.md F1 to F7): {@code OpenInquiry} and {@code RemindInquiry} are
 * outbox commands, {@code NoteInquiry} runs in the sender's unit of work. {@code InquirySaga} sends
 * {@code OpenInquiry} keyed by the request id. An {@link Inquiries.Desk} built with {@code
 * rejecting} refuses {@code OpenInquiry} with a {@link FinalFailure}.
 */
public final class Inquiries {

  private Inquiries() {}

  @Aggregate
  public static final class Inquiry {

    @AggregateIdentifier private String inquiryId;
  }

  @DomainEvent(aggregate = Inquiry.class)
  public record InquiryRaised(@AggregateIdentifier String inquiryId, String requestId) {}

  @DomainEvent(aggregate = Inquiry.class)
  public record InquiryClosed(@AggregateIdentifier String inquiryId) {}

  @Command(delivery = CommandDelivery.OUTBOX)
  public record OpenInquiry(String inquiryId) {}

  @Command
  public record NoteInquiry(String inquiryId) {}

  @Command(delivery = CommandDelivery.OUTBOX)
  public record RemindInquiry(String inquiryId) {}

  /** One handling: the command and the identity its handler saw. */
  public record Handled(Object command, CommandId commandId) {}

  /** The desk refused to open the inquiry, for good. */
  public static final class InquiryRefused extends RuntimeException implements FinalFailure {

    public InquiryRefused() {
      super("inquiry refused");
    }
  }

  /** Handles the three commands and records each handling. */
  public static final class Desk {

    private final boolean rejecting;
    private final List<Handled> handled = new CopyOnWriteArrayList<>();

    public Desk(boolean rejecting) {
      this.rejecting = rejecting;
    }

    @CommandHandler
    public void open(OpenInquiry command, CommandId commandId) {
      if (rejecting) {
        throw new InquiryRefused();
      }
      handled.add(new Handled(command, commandId));
    }

    @CommandHandler
    public void note(NoteInquiry command, CommandId commandId) {
      handled.add(new Handled(command, commandId));
    }

    @CommandHandler
    public void remind(RemindInquiry command, CommandId commandId) {
      handled.add(new Handled(command, commandId));
    }

    public List<Handled> handled() {
      return List.copyOf(handled);
    }
  }

  @Saga
  public static final class InquirySaga {

    public static final String RAISED = "raised";

    @SagaId private String sagaId;

    private CommandGateway commandGateway;

    @StartSaga
    @SagaStep(associationProperty = "inquiryId")
    public void raised(InquiryRaised event) {
      commandGateway.send(
          new OpenInquiry(event.inquiryId()), IdempotencyKey.of("request", event.requestId()));
    }

    @SagaCompensation(forStep = RAISED)
    public void withdraw() {
      // Nothing to undo in this model.
    }

    @EndSaga
    @SagaStep(associationProperty = "inquiryId")
    public void closed(InquiryClosed event) {
      // Terminal step.
    }
  }
}
