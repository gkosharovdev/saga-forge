package io.github.gkosharovdev.sagaforge.runtime.fixtures.keyed;

import io.github.gkosharovdev.sagaforge.core.annotation.EndSaga;
import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaId;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaStep;
import io.github.gkosharovdev.sagaforge.core.annotation.StartSaga;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import io.github.gkosharovdev.sagaforge.core.command.ScheduledCommandId;
import io.github.gkosharovdev.sagaforge.core.lifecycle.SagaContext;

/** Sends, schedules and reschedules keyed commands from its steps (specs/021 D8). */
@Saga
public final class KeyedSaga {

  @SagaId private String sagaId;

  private SagaContext context;

  private CommandGateway commandGateway;

  @StartSaga
  @SagaStep(associationProperty = "inquiryId")
  public void onStarted(KeyedEvents.Started event) {
    IdempotencyKey key = IdempotencyKey.of(event.key());
    commandGateway.send(new KeyedCommands.Open(event.inquiryId()), key);
    commandGateway.send(new KeyedCommands.Note(event.inquiryId()), key);
    commandGateway.send(new KeyedCommands.Note(event.inquiryId()), key);
    ScheduledCommandId first =
        commandGateway.schedule(new KeyedCommands.Remind(event.inquiryId()), event.at(), key);
    ScheduledCommandId second =
        commandGateway.schedule(new KeyedCommands.Remind(event.inquiryId()), event.at(), key);
    context.putState("scheduled", first.value());
    context.putState("sameHandle", Boolean.toString(first.equals(second)));
    if (event.movedAt() != null) {
      context.putState(
          "movedAtOnce", Boolean.toString(commandGateway.reschedule(first, event.movedAt())));
    }
  }

  @SagaStep(associationProperty = "inquiryId")
  public void onMoved(KeyedEvents.Moved event) {
    ScheduledCommandId id =
        ScheduledCommandId.of(KeyedCommands.Remind.class, IdempotencyKey.of(event.key()));
    context.putState("moved", Boolean.toString(commandGateway.reschedule(id, event.at())));
  }

  @EndSaga
  @SagaStep(associationProperty = "inquiryId")
  public void onFinished(KeyedEvents.Finished event) {}
}
