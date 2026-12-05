package io.github.gkosharovdev.sagaforge.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import io.github.gkosharovdev.sagaforge.core.command.ScheduledCommandId;
import io.github.gkosharovdev.sagaforge.core.execution.harness.InMemorySagaContextStore;
import io.github.gkosharovdev.sagaforge.core.execution.harness.MapHandlerInstanceProvider;
import io.github.gkosharovdev.sagaforge.core.execution.harness.RecordingEventDispatcher;
import io.github.gkosharovdev.sagaforge.core.spi.Outbox;
import io.github.gkosharovdev.sagaforge.core.spi.OutgoingCommand;
import io.github.gkosharovdev.sagaforge.core.spi.OutgoingMessages;
import io.github.gkosharovdev.sagaforge.core.spi.ScheduledMessage;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.keyed.Inquiry;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.keyed.KeyedCommands;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.keyed.KeyedEvents;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.keyed.KeyedSaga;
import io.github.gkosharovdev.sagaforge.runtime.support.CapturingOutbox;
import io.github.gkosharovdev.sagaforge.runtime.support.InMemoryTransactionBoundary;
import io.github.gkosharovdev.sagaforge.runtime.support.RecordingLogger;
import io.github.gkosharovdev.sagaforge.runtime.support.SchedulingOutbox;
import io.github.gkosharovdev.sagaforge.runtime.support.TransactionalInMemoryStorageProvider;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The runtime's keyed {@code send}, {@code schedule} and {@code reschedule}
 * (specs/021-sender-command-identity contracts/gateway-and-identity.md; tasks.md T018, T025, T033).
 * The message store's refusal of a retained id is the transport's ({@code
 * KeyedCommandTransportTest}).
 */
class KeyedCommandGatewayTest {

  private static final Instant AT = Instant.parse("2027-01-10T08:00:00Z");
  private static final Instant LATER = AT.plusSeconds(3_600);
  private static final IdempotencyKey KEY = IdempotencyKey.of("request-42");

  private final InMemoryTransactionBoundary boundary = new InMemoryTransactionBoundary();
  private final InMemorySagaContextStore contexts = new InMemorySagaContextStore();
  private final KeyedCommands commands = new KeyedCommands();
  private final RecordingLogger logger = new RecordingLogger();
  private final AtomicInteger unitsOfWork = new AtomicInteger();

  private SagaRuntime runtime(Outbox outbox) {
    SagaRuntime runtime =
        SagaRuntime.builder()
            .register(KeyedSaga.class, KeyedCommands.class, Inquiry.class)
            .storage(new TransactionalInMemoryStorageProvider(boundary))
            .contextStore(contexts)
            .transactions(boundary)
            .dispatcher(new RecordingEventDispatcher())
            .outbox(outbox)
            .handlerInstances(new MapHandlerInstanceProvider().register(commands))
            .sagaIds(() -> "saga-1")
            .unitOfWorkIds(() -> "uow-" + unitsOfWork.incrementAndGet())
            .logger(logger)
            .build();
    runtime.start();
    return runtime;
  }

  private String context(String key) {
    return contexts.find("saga-1").orElseThrow().values().get(key).toString();
  }

  private static List<OutgoingCommand> commandsOf(List<OutgoingMessages> batches) {
    return batches.stream().flatMap(batch -> batch.commands().stream()).toList();
  }

  // ----- US1: outside a saga

  @Test
  @DisplayName("US1: a keyed outbox send outside a saga is stored with the keyed identity")
  void outboxSendOutsideASaga() {
    CapturingOutbox outbox = CapturingOutbox.inTransaction(boundary).supportingCommands();
    SagaRuntime runtime = runtime(outbox);

    runtime.commandGateway().send(new KeyedCommands.Open("i-1"), KEY);
    runtime.commandGateway().send(new KeyedCommands.Open("i-1"), KEY);

    CommandId expected = CommandId.keyed(KeyedCommands.Open.class, KEY);
    assertThat(commandsOf(outbox.committed()))
        .extracting(OutgoingCommand::commandId)
        .containsExactly(expected, expected);
    assertThat(expected.sagaScoped()).isFalse();
    assertThat(commands.handled()).isEmpty();
  }

  @Test
  @DisplayName("US1: a null key is rejected and nothing is stored")
  void nullKey() {
    CapturingOutbox outbox = CapturingOutbox.inTransaction(boundary).supportingCommands();
    SagaRuntime runtime = runtime(outbox);

    assertThatThrownBy(() -> runtime.commandGateway().send(new KeyedCommands.Open("i-1"), null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("key");
    assertThat(commandsOf(outbox.committed())).isEmpty();
  }

  // ----- US2: immediate commands and saga steps

  @Test
  @DisplayName("US2: a keyed immediate send runs at once with the keyed identity, each time (D5)")
  void immediateSendOutsideASaga() {
    SagaRuntime runtime = runtime(CapturingOutbox.inTransaction(boundary).supportingCommands());

    runtime.commandGateway().send(new KeyedCommands.Note("i-1"), KEY);
    runtime.commandGateway().send(new KeyedCommands.Note("i-1"), KEY);

    CommandId expected = CommandId.keyed(KeyedCommands.Note.class, KEY);
    assertThat(commands.handled())
        .extracting(KeyedCommands.Handled::commandId)
        .containsExactly(expected, expected);
  }

  @Test
  @DisplayName(
      "US2: in a step a keyed send is saga-scoped with the keyed value; a repeat in one unit of"
          + " work is skipped")
  void keyedSendInAStep() {
    SchedulingOutbox outbox = new SchedulingOutbox(boundary).supportingCommands();
    SagaRuntime runtime = runtime(outbox);

    runtime.receive(new KeyedEvents.Started("i-1", "request-42", AT, null));

    CommandId open = commandsOf(outbox.committed()).get(0).commandId();
    assertThat(commandsOf(outbox.committed())).hasSize(1);
    assertThat(open.value()).isEqualTo(CommandId.keyed(KeyedCommands.Open.class, KEY).value());
    assertThat(open.keyed()).isTrue();
    assertThat(open.sagaScoped()).isTrue();
    assertThat(open.sagaId()).isEqualTo("saga-1");
    assertThat(open.stepName()).isEqualTo("onStarted");
    assertThat(open.ordinal()).isEqualTo(1);

    assertThat(commands.handled())
        .singleElement()
        .satisfies(
            handled -> {
              assertThat(handled.command()).isEqualTo(new KeyedCommands.Note("i-1"));
              assertThat(handled.commandId().value())
                  .isEqualTo(CommandId.keyed(KeyedCommands.Note.class, KEY).value());
              assertThat(handled.commandId().ordinal()).isEqualTo(1);
            });
    assertThat(logger.byEvent("saga.command.skipped"))
        .anySatisfy(
            logged -> {
              assertThat(logged.keys()).containsEntry("keyed", "true");
              assertThat(logged.keys())
                  .containsEntry("command", KeyedCommands.Note.class.getName());
            });
  }

  // ----- US3: schedule and reschedule

  @Test
  @DisplayName(
      "US3: a keyed schedule uses the keyed value as message id and handle; twice in one unit of"
          + " work stores one")
  void keyedSchedule() {
    SchedulingOutbox outbox = new SchedulingOutbox(boundary).supportingCommands();
    SagaRuntime runtime = runtime(outbox);

    runtime.receive(new KeyedEvents.Started("i-1", "request-42", AT, null));

    String expected = ScheduledCommandId.of(KeyedCommands.Remind.class, KEY).value();
    assertThat(context("scheduled")).isEqualTo(expected);
    assertThat(context("sameHandle")).isEqualTo("true");
    assertThat(outbox.scheduled())
        .singleElement()
        .satisfies(
            message -> {
              assertThat(message.messageId()).isEqualTo(expected);
              assertThat(message.notBefore()).isEqualTo(AT);
              assertThat(message.commandId().keyed()).isTrue();
              assertThat(message.commandId().sagaScoped()).isTrue();
              assertThat(message.commandId().stepName()).isEqualTo("onStarted");
            });
  }

  @Test
  @DisplayName(
      "US3: rescheduling a command scheduled in the same unit of work moves it in the batch")
  void rescheduleInSameUnitOfWork() {
    SchedulingOutbox outbox = new SchedulingOutbox(boundary).supportingCommands();
    SagaRuntime runtime = runtime(outbox);

    runtime.receive(new KeyedEvents.Started("i-1", "request-42", AT, LATER));

    assertThat(context("movedAtOnce")).isEqualTo("true");
    assertThat(outbox.scheduled())
        .singleElement()
        .extracting(ScheduledMessage::notBefore)
        .isEqualTo(LATER);
  }

  @Test
  @DisplayName("US3: rescheduling later goes through Outbox.reschedule in the unit of work")
  void rescheduleLater() {
    SchedulingOutbox outbox = new SchedulingOutbox(boundary).supportingCommands();
    SagaRuntime runtime = runtime(outbox);
    runtime.receive(new KeyedEvents.Started("i-1", "request-42", AT, null));

    runtime.receive(new KeyedEvents.Moved("i-1", "request-42", LATER));

    assertThat(context("moved")).isEqualTo("true");
    assertThat(outbox.due(AT)).isEmpty();
    assertThat(outbox.due(LATER)).hasSize(1);
  }

  @Test
  @DisplayName("US3: a leased command is not rescheduled")
  void rescheduleLeased() {
    SchedulingOutbox outbox = new SchedulingOutbox(boundary).supportingCommands();
    SagaRuntime runtime = runtime(outbox);
    runtime.receive(new KeyedEvents.Started("i-1", "request-42", AT, null));
    outbox.lease(context("scheduled"));

    runtime.receive(new KeyedEvents.Moved("i-1", "request-42", LATER));

    assertThat(context("moved")).isEqualTo("false");
  }

  @Test
  @DisplayName("US3: outside a unit of work, schedule and reschedule open one of their own")
  void outsideAUnitOfWork() {
    SchedulingOutbox outbox = new SchedulingOutbox(boundary).supportingCommands();
    SagaRuntime runtime = runtime(outbox);

    ScheduledCommandId id =
        runtime.commandGateway().schedule(new KeyedCommands.Remind("i-9"), AT, KEY);
    boolean moved = runtime.commandGateway().reschedule(id, LATER);

    assertThat(id).isEqualTo(ScheduledCommandId.of(KeyedCommands.Remind.class, KEY));
    assertThat(moved).isTrue();
    assertThat(outbox.scheduled())
        .singleElement()
        .satisfies(
            message -> {
              assertThat(message.notBefore()).isEqualTo(LATER);
              assertThat(message.commandId())
                  .isEqualTo(CommandId.keyed(KeyedCommands.Remind.class, KEY));
            });
  }

  @Test
  @DisplayName("US3: null arguments are rejected")
  void nullArguments() {
    SagaRuntime runtime = runtime(new SchedulingOutbox(boundary).supportingCommands());

    assertThatThrownBy(
            () -> runtime.commandGateway().schedule(new KeyedCommands.Remind("i-9"), AT, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> runtime.commandGateway().schedule(new KeyedCommands.Remind("i-9"), null, KEY))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> runtime.commandGateway().reschedule(null, AT))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                runtime
                    .commandGateway()
                    .reschedule(ScheduledCommandId.of(KeyedCommands.Remind.class, KEY), null))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
