package io.github.gkosharovdev.sagaforge.transport.inmemory;

import static io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness.await;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.command.CommandFailed;
import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import io.github.gkosharovdev.sagaforge.core.execution.harness.InMemorySagaContextStore;
import io.github.gkosharovdev.sagaforge.core.execution.harness.MapHandlerInstanceProvider;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailure;
import io.github.gkosharovdev.sagaforge.core.spi.CommandReceiver;
import io.github.gkosharovdev.sagaforge.core.spi.LocalTransaction;
import io.github.gkosharovdev.sagaforge.core.spi.OutboxCommand;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import io.github.gkosharovdev.sagaforge.core.spi.store.UnreadableMessageException;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.runtime.support.InMemoryTransactionBoundary;
import io.github.gkosharovdev.sagaforge.runtime.support.TransactionalInMemoryStorageProvider;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.BillingSaga;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.CardDeclined;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.CardService;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.ChargeCard;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.InMemoryMessageStore;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.RecordingCommandReceiver;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * A given-up outbox command no saga sent is announced exactly once as a {@link CommandFailed}
 * through the transport (specs/022-outbox-failure-policy US3, contracts/command-failed-event.md F1
 * to F4, Property 53).
 */
class CommandFailedAcceptanceTest {

  private static final Duration WAIT = Duration.ofSeconds(10);
  private static final IdempotencyKey KEY = IdempotencyKey.of("invoice", "i-1");
  private static final CommandId KEYED = CommandId.keyed(ChargeCard.class, KEY);

  private final InMemoryTransactionBoundary boundary = new InMemoryTransactionBoundary();
  private final InMemoryMessageStore log = new InMemoryMessageStore();
  private final CardService cards = new CardService();
  private InMemoryTransport transport;
  private SagaRuntime runtime;

  private void assemble(TransportSettings settings) {
    transport =
        InMemoryTransport.builder()
            .messageStore(log)
            .transactions(boundary)
            .settings(settings)
            .build();
    runtime =
        SagaRuntime.builder()
            .register(BillingSaga.class, CardService.class, ChargeCard.class)
            .storage(new TransactionalInMemoryStorageProvider(boundary))
            .contextStore(new InMemorySagaContextStore())
            .transactions(boundary)
            .dispatcher(transport.dispatcher())
            .outbox(transport.outbox())
            .handlerInstances(new MapHandlerInstanceProvider().register(cards))
            .build();
    runtime.start();
  }

  @AfterEach
  void stop() {
    if (transport != null) {
      transport.stop(Duration.ofSeconds(5));
    }
  }

  private void send() {
    runtime.commandGateway().send(new ChargeCard("i-1"), KEY);
  }

  private List<StoredMessage> commandFailedEvents() {
    return log.all().stream()
        .filter(message -> message.payloadType().equals(CommandFailed.class.getName()))
        .toList();
  }

  private CommandFailed awaitOneEvent() {
    await(() -> log.get(KEYED.value()).status() == MessageStatus.SET_ASIDE, WAIT, "set aside");
    await(
        () ->
            commandFailedEvents().stream().allMatch(m -> m.status() == MessageStatus.CONSUMED)
                && !commandFailedEvents().isEmpty(),
        WAIT,
        "the CommandFailed event to be delivered");
    assertThat(commandFailedEvents()).hasSize(1);
    return (CommandFailed) commandFailedEvents().get(0).payload();
  }

  @Test
  @DisplayName("F1, F3: a keyed non-saga command failing FINAL gives one event with its key")
  void finalFailure() {
    assemble(TransportHarness.FAST);
    cards.decline();
    send();
    transport.start(runtime, runtime.commandReceiver());

    CommandFailed event = awaitOneEvent();

    assertThat(event.commandId()).isEqualTo(KEYED);
    assertThat(event.eventId()).isEqualTo(KEYED.value() + ":FAILED");
    assertThat(event.classification()).isEqualTo(FailureClassification.FINAL);
    assertThat(event.causes().decidingType()).isEqualTo(CardDeclined.class.getName());
    assertThat(event.attempts()).isEqualTo(1);
  }

  @Test
  @DisplayName("F1: an unmarked failure is announced EXHAUSTED after the budget")
  void exhausted() {
    assemble(TransportHarness.FAST.withMaxAttempts(2));
    cards.failNext(100);
    send();
    transport.start(runtime, runtime.commandReceiver());

    CommandFailed event = awaitOneEvent();

    assertThat(event.classification()).isEqualTo(FailureClassification.EXHAUSTED);
    assertThat(event.attempts()).isEqualTo(2);
    assertThat(cards.charges()).hasSize(2);
  }

  @Test
  @DisplayName("F1: an unreadable command is announced FINAL")
  void unreadable() {
    assemble(TransportHarness.FAST);
    send();
    log.markUnreadable(KEYED.value());
    transport.start(runtime, runtime.commandReceiver());

    CommandFailed event = awaitOneEvent();

    assertThat(event.classification()).isEqualTo(FailureClassification.FINAL);
    assertThat(event.causes().outermost()).isEqualTo(UnreadableMessageException.class.getName());
    assertThat(cards.charges()).isEmpty();
  }

  @Test
  @DisplayName("F4, Property 53: a report failing after the set-aside still gives one event")
  void injectedReportFailure() {
    assemble(TransportHarness.FAST);
    cards.decline();
    send();
    AtomicInteger failuresLeft = new AtomicInteger(1);
    CommandReceiver commands = runtime.commandReceiver();
    CommandReceiver failingOnce =
        new CommandReceiver() {
          @Override
          public void receive(OutboxCommand delivery) {
            commands.receive(delivery);
          }

          @Override
          public void receiveFailure(
              CommandFailure failure, Consumer<LocalTransaction> inTransaction) {
            commands.receiveFailure(
                failure,
                tx -> {
                  inTransaction.accept(tx);
                  if (failuresLeft.getAndDecrement() > 0) {
                    throw new IllegalStateException("crash after the set-aside");
                  }
                });
          }
        };
    transport.start(runtime, failingOnce);

    awaitOneEvent();

    assertThat(failuresLeft.get()).isNegative();
    assertThat(cards.charges()).hasSize(2);
  }

  @Test
  @DisplayName("F1: a host receiver sees non-saga reports and sets the command aside")
  void hostReceiver() {
    assemble(TransportHarness.FAST);
    send();
    RecordingCommandReceiver host =
        new RecordingCommandReceiver(
            boundary,
            command -> {
              throw new CardDeclined("i-1");
            });
    transport.start(runtime, host);

    await(() -> log.get(KEYED.value()).status() == MessageStatus.SET_ASIDE, WAIT, "set aside");

    assertThat(host.reports())
        .singleElement()
        .satisfies(report -> assertThat(report.sagaScoped()).isFalse());
    assertThat(commandFailedEvents()).isEmpty();
  }

  @Test
  @DisplayName("F1: a receiver without receiveFailure keeps the plain set-aside")
  void receiverWithoutFailureReports() {
    assemble(TransportHarness.FAST);
    send();
    CommandReceiver legacy =
        delivery -> {
          throw new CardDeclined("i-1");
        };
    transport.start(runtime, legacy);

    await(() -> log.get(KEYED.value()).status() == MessageStatus.SET_ASIDE, WAIT, "set aside");

    assertThat(log.get(KEYED.value()).attempts()).isEqualTo(1);
    assertThat(commandFailedEvents()).isEmpty();
  }
}
