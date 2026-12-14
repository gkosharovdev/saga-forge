package io.github.gkosharovdev.sagaforge.runtime.fixtures.associations;

import io.github.gkosharovdev.sagaforge.core.annotation.EndSaga;
import io.github.gkosharovdev.sagaforge.core.annotation.RetryPolicy;
import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaCompensation;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaId;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaStep;
import io.github.gkosharovdev.sagaforge.core.annotation.StartCompensation;
import io.github.gkosharovdev.sagaforge.core.annotation.StartSaga;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.lifecycle.SagaContext;

/**
 * booking-service's reopen saga, reduced ({@code specs/025-additional-associations} quickstart):
 * started on {@code bookingId}, it associates itself with the change request, and the change
 * request's events step on {@code changeRequestId}.
 */
@Saga
public final class ReopenSaga {

  public static final String REQUESTED = "onReopenRequested";
  public static final String PREPARED = "onReopenPrepared";
  public static final String CLAIM = "onClaimReleased";
  public static final String DONE = "onReopenDone";
  public static final String REJECTED = "onReopenRejected";
  public static final String UNDO = "cancelReopen";

  @SagaId private String sagaId;

  private SagaContext context;

  private CommandGateway commandGateway;

  private final ReopenScript script;

  public ReopenSaga(ReopenScript script) {
    this.script = script;
  }

  @StartSaga
  @SagaStep(associationProperty = "bookingId", retry = @RetryPolicy(maxAttempts = 3))
  public void onReopenRequested(ReopenRequested event) {
    context.associateWith("changeRequestId", event.changeRequestId());
    context.putState("changeRequestId", event.changeRequestId());
    if (script.secondChangeRequestId() != null) {
      context.associateWith("changeRequestId", script.secondChangeRequestId());
    }
    String[] once = script.takeOnceAssociation();
    if (once != null) {
      context.associateWith(once[0], once[1]);
    }
    script.afterStartAssociation();
    commandGateway.send(new PrepareReopen(event.bookingId(), event.changeRequestId()));
  }

  @SagaStep(associationProperty = "changeRequestId")
  public void onReopenPrepared(ReopenPrepared event) {
    // Proves an in-process event of the start unit of work routes on the added association.
  }

  @SagaStep(associationProperty = "bookingId")
  public void onClaimReleased(ClaimReleased event) {
    context.associateWith("claimId", event.claimId());
    script.afterClaimAssociation();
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

  @SagaCompensation(forStep = REQUESTED)
  public void cancelReopen() {
    if (script.associatesInCompensation()) {
      context.associateWith("cancelId", "x-1");
    }
    String changeRequestId = context.getState("changeRequestId", String.class).orElseThrow();
    commandGateway.send(new CancelReopen(sagaId, changeRequestId));
  }
}
