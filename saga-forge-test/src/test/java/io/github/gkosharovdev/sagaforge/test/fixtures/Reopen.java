package io.github.gkosharovdev.sagaforge.test.fixtures;

import io.github.gkosharovdev.sagaforge.core.annotation.Aggregate;
import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;
import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.DomainEvent;
import io.github.gkosharovdev.sagaforge.core.annotation.EndSaga;
import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaCompensation;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaId;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaStep;
import io.github.gkosharovdev.sagaforge.core.annotation.StartCompensation;
import io.github.gkosharovdev.sagaforge.core.annotation.StartSaga;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.failure.FinalFailure;
import io.github.gkosharovdev.sagaforge.core.lifecycle.SagaContext;

/**
 * booking-service's reopen saga, reduced ({@code specs/025-additional-associations} quickstart): it
 * starts on {@code bookingId}, associates itself with its change request, and the change request's
 * events step on {@code changeRequestId}.
 */
public final class Reopen {

  private Reopen() {}

  @Aggregate
  public static final class Booking {

    @AggregateIdentifier private String bookingId;
  }

  /**
   * Asks to reopen a booking for one change request. {@code alsoAssociate}, when set, is a second
   * value the start step tries for {@code changeRequestId}; {@code refuse} makes the start step
   * fail finally after associating.
   */
  @DomainEvent(aggregate = Booking.class)
  public record ReopenRequested(
      @AggregateIdentifier String bookingId,
      String changeRequestId,
      String alsoAssociate,
      boolean refuse) {

    public ReopenRequested(String bookingId, String changeRequestId) {
      this(bookingId, changeRequestId, null, false);
    }
  }

  @DomainEvent(aggregate = Booking.class)
  public record ReopenDone(@AggregateIdentifier String bookingId, String changeRequestId) {}

  @DomainEvent(aggregate = Booking.class)
  public record ReopenRejected(@AggregateIdentifier String bookingId, String changeRequestId) {}

  @Command
  public record PrepareReopen(String bookingId, String changeRequestId) {}

  @Command
  public record CancelReopen(String bookingId, String changeRequestId) {}

  /** The booking refused the reopen outright. */
  public static final class ReopenRefused extends RuntimeException implements FinalFailure {

    public ReopenRefused() {
      super("reopen refused");
    }
  }

  @Saga
  public static final class ReopenSaga {

    @SagaId private String sagaId;

    private SagaContext context;

    private CommandGateway commandGateway;

    @StartSaga
    @SagaStep(associationProperty = "bookingId")
    public void onReopenRequested(ReopenRequested event) {
      context.associateWith("changeRequestId", event.changeRequestId());
      context.putState("bookingId", event.bookingId());
      context.putState("changeRequestId", event.changeRequestId());
      if (event.alsoAssociate() != null) {
        context.associateWith("changeRequestId", event.alsoAssociate());
      }
      if (event.refuse()) {
        throw new ReopenRefused();
      }
      commandGateway.send(new PrepareReopen(event.bookingId(), event.changeRequestId()));
    }

    @EndSaga
    @SagaStep(associationProperty = "changeRequestId")
    public void onReopenDone(ReopenDone event) {
      // Outcome "onReopenDone".
    }

    @StartCompensation
    @SagaStep(associationProperty = "changeRequestId")
    public void onReopenRejected(ReopenRejected event) {
      // The rejection is the failure outcome.
    }

    @SagaCompensation(forStep = "onReopenRequested")
    public void cancelReopen() {
      commandGateway.send(
          new CancelReopen(
              context.getState("bookingId", String.class).orElseThrow(),
              context.getState("changeRequestId", String.class).orElseThrow()));
    }
  }
}
