package io.github.gkosharovdev.sagaforge.runtime.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.command.CommandFailed;
import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import io.github.gkosharovdev.sagaforge.core.execution.harness.InMemorySagaContextStore;
import io.github.gkosharovdev.sagaforge.core.execution.harness.MapHandlerInstanceProvider;
import io.github.gkosharovdev.sagaforge.core.execution.harness.RecordingEventDispatcher;
import io.github.gkosharovdev.sagaforge.core.failure.FailureCauses;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailure;
import io.github.gkosharovdev.sagaforge.core.spi.OutgoingMessages;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.commandfailure.Parcel;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.commandfailure.ParcelFixture;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.commandfailure.ParcelSaga;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.commandfailure.ParcelService;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.commandfailure.ShipParcel;
import io.github.gkosharovdev.sagaforge.runtime.support.CapturingOutbox;
import io.github.gkosharovdev.sagaforge.runtime.support.InMemoryTransactionBoundary;
import io.github.gkosharovdev.sagaforge.runtime.support.RecordingLogger;
import io.github.gkosharovdev.sagaforge.runtime.support.TestTransport;
import io.github.gkosharovdev.sagaforge.runtime.support.TestTransport.Ending;
import io.github.gkosharovdev.sagaforge.runtime.support.TransactionalInMemoryStorageProvider;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * A given-up outbox command no saga sent is set aside and announced as one {@code CommandFailed} in
 * one transaction (specs/022-outbox-failure-policy contracts/command-failed-event.md F2).
 */
class ReportCommandFailureTest {

  private static final String CAUSE = "com.example.Rejected";

  private final InMemoryTransactionBoundary boundary = new InMemoryTransactionBoundary();
  private final CapturingOutbox outbox =
      CapturingOutbox.inTransaction(boundary).supportingCommands();
  private final RecordingLogger logger = new RecordingLogger();
  private final TestTransport transport = new TestTransport();

  private SagaRuntime runtime(boolean commandFailedEvents) {
    SagaRuntime runtime =
        SagaRuntime.builder()
            .register(ParcelSaga.class, ParcelService.class, Parcel.class)
            .storage(new TransactionalInMemoryStorageProvider(boundary))
            .contextStore(new InMemorySagaContextStore())
            .transactions(boundary)
            .dispatcher(new RecordingEventDispatcher())
            .outbox(outbox)
            .handlerInstances(new MapHandlerInstanceProvider().register(new ParcelService()))
            .logger(logger)
            .commandFailedEvents(commandFailedEvents)
            .build();
    runtime.start();
    transport.connect(runtime).connectCommands(runtime.commandReceiver());
    return runtime;
  }

  private static CommandFailure unscoped() {
    CommandId id = CommandId.keyed(ShipParcel.class, IdempotencyKey.of("parcel", "p-1"));
    return new CommandFailure(
        id, FailureClassification.FINAL, CAUSE, 2, new FailureCauses(List.of(CAUSE), false, CAUSE));
  }

  private List<CommandFailed> announced() {
    return outbox.committed().stream()
        .flatMap(batch -> batch.events().stream())
        .filter(CommandFailed.class::isInstance)
        .map(CommandFailed.class::cast)
        .toList();
  }

  @Test
  @DisplayName("F2: set aside and one CommandFailed, last in events and recordedEvents")
  void announces() {
    runtime(true);
    CommandFailure report = unscoped();

    transport.reportFailure(report);

    assertThat(transport.setAsides())
        .singleElement()
        .satisfies(setAside -> assertThat(setAside.ending()).isEqualTo(Ending.COMMITTED));
    OutgoingMessages batch = outbox.committed().get(outbox.committed().size() - 1);
    assertThat(batch.sagaId()).isNull();
    assertThat(batch.events()).last().isInstanceOf(CommandFailed.class);
    assertThat(batch.recordedEvents()).last().isInstanceOf(CommandFailed.class);
    assertThat(announced())
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event.eventId()).isEqualTo(report.commandId().value() + ":FAILED");
              assertThat(event.commandId()).isEqualTo(report.commandId());
              assertThat(event.commandId().keyed()).isTrue();
              assertThat(event.commandType()).isEqualTo(ShipParcel.class.getName());
              assertThat(event.classification()).isEqualTo(FailureClassification.FINAL);
              assertThat(event.causes().decidingType()).isEqualTo(CAUSE);
              assertThat(event.attempts()).isEqualTo(2);
            });
    assertThat(logger.byEvent("saga.command.failed"))
        .singleElement()
        .satisfies(
            logged ->
                assertThat(logged.keys())
                    .containsEntry("commandType", ShipParcel.class.getName())
                    .containsEntry("classification", "FINAL")
                    .containsEntry("decidedBy", CAUSE)
                    .containsEntry("keyed", "true"));
    assertThat(logger.byEvent("saga.command.failure.ignored")).isEmpty();
  }

  @Test
  @DisplayName("F2: with CommandFailed events off the command is only set aside")
  void eventsOff() {
    runtime(false);

    transport.reportFailure(unscoped());

    assertThat(transport.setAsides()).singleElement();
    assertThat(announced()).isEmpty();
  }

  @Test
  @DisplayName("F4: a failing set-aside rolls the event back too")
  void failingSetAside() {
    SagaRuntime runtime = runtime(true);
    IllegalStateException storeDown = new IllegalStateException("store down");

    assertThatThrownBy(
            () ->
                runtime
                    .commandReceiver()
                    .receiveFailure(
                        unscoped(),
                        tx -> {
                          throw storeDown;
                        }))
        .isSameAs(storeDown);
    assertThat(announced()).isEmpty();
  }

  @Test
  @DisplayName("F2: a saga-scoped report keeps 012's reaction and announces nothing")
  void sagaScoped() {
    ParcelFixture fixture = new ParcelFixture();
    fixture.packed("p-1");

    fixture
        .transport()
        .reportFailure(
            ParcelFixture.report(fixture.sent(ShipParcel.class), FailureClassification.FINAL, 1));

    assertThat(fixture.outcomes()).hasSize(1);
    assertThat(fixture.logger().byEvent("saga.command.failed")).isEmpty();
  }
}
