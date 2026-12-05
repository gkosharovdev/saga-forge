package io.github.gkosharovdev.sagaforge.transport.inmemory;

import static io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness.await;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.command.CommandFailed;
import io.github.gkosharovdev.sagaforge.core.execution.harness.InMemorySagaContextStore;
import io.github.gkosharovdev.sagaforge.core.execution.harness.MapHandlerInstanceProvider;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailure;
import io.github.gkosharovdev.sagaforge.core.spi.CommandReceiver;
import io.github.gkosharovdev.sagaforge.core.spi.LocalTransaction;
import io.github.gkosharovdev.sagaforge.core.spi.OutboxCommand;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.runtime.support.InMemoryTransactionBoundary;
import io.github.gkosharovdev.sagaforge.runtime.support.TransactionalInMemoryStorageProvider;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.BillingSaga;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.CardService;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.ChargeCard;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.InvoiceIssued;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.InMemoryMessageStore;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;

/**
 * Property 53 ({@code specs/022-outbox-failure-policy}): for every outbox command given up on, the
 * transport stores exactly one {@code CommandFailed} event when no saga sent it and none when a
 * saga did, whether the failure is {@code FINAL} or {@code EXHAUSTED} and however often the report
 * fails after its set-aside.
 */
class CommandFailedExactlyOnceProperty {

  private static final Duration WAIT = Duration.ofSeconds(10);

  @Property(tries = 16)
  void exactlyOnceForNonSagaCommands(
      @ForAll boolean sagaScoped,
      @ForAll boolean finalFailure,
      @ForAll @IntRange(min = 0, max = 2) int reportFailures) {
    InMemoryTransactionBoundary boundary = new InMemoryTransactionBoundary();
    InMemoryMessageStore log = new InMemoryMessageStore();
    TransactionalInMemoryStorageProvider storage =
        new TransactionalInMemoryStorageProvider(boundary);
    CardService cards = new CardService();
    if (finalFailure) {
      cards.decline();
    } else {
      cards.failNext(100);
    }
    InMemoryTransport transport =
        InMemoryTransport.builder()
            .messageStore(log)
            .transactions(boundary)
            .settings(TransportHarness.FAST.withMaxAttempts(2))
            .build();
    SagaRuntime runtime =
        SagaRuntime.builder()
            .register(BillingSaga.class, CardService.class, ChargeCard.class)
            .storage(storage)
            .contextStore(new InMemorySagaContextStore())
            .transactions(boundary)
            .dispatcher(transport.dispatcher())
            .outbox(transport.outbox())
            .handlerInstances(new MapHandlerInstanceProvider().register(cards))
            .build();
    runtime.start();
    String sagaId =
        sagaScoped ? runtime.receive(new InvoiceIssued("i-1")).results().get(0).sagaId() : null;
    if (!sagaScoped) {
      runtime.commandGateway().send(new ChargeCard("i-1"));
    }
    transport.start(runtime, failingReports(runtime.commandReceiver(), reportFailures));
    try {
      await(
          () ->
              command(log) != null
                  && command(log).status() == MessageStatus.SET_ASIDE
                  && log.all().stream().noneMatch(m -> m.status() == MessageStatus.UNCONSUMED)
                  && (sagaId == null
                      || storage.committed().findById(sagaId).orElseThrow().status()
                          != SagaStatus.COMPENSATING),
          WAIT,
          "the command set aside and a quiet log");

      List<CommandFailed> announced =
          log.all().stream()
              .map(StoredMessage::payload)
              .filter(CommandFailed.class::isInstance)
              .map(CommandFailed.class::cast)
              .toList();
      if (sagaScoped) {
        assertThat(announced).isEmpty();
      } else {
        assertThat(announced)
            .singleElement()
            .satisfies(
                event ->
                    assertThat(event.classification())
                        .isEqualTo(
                            finalFailure
                                ? FailureClassification.FINAL
                                : FailureClassification.EXHAUSTED));
      }
    } finally {
      transport.stop(Duration.ofSeconds(5));
    }
  }

  private static StoredMessage command(InMemoryMessageStore log) {
    return log.all().stream()
        .filter(m -> m.payloadType().equals(ChargeCard.class.getName()))
        .findFirst()
        .orElse(null);
  }

  /** The runtime's receiver, whose report throws {@code failures} times after its set-aside. */
  private static CommandReceiver failingReports(CommandReceiver commands, int failures) {
    AtomicInteger left = new AtomicInteger(failures);
    return new CommandReceiver() {
      @Override
      public void receive(OutboxCommand delivery) {
        commands.receive(delivery);
      }

      @Override
      public void receiveFailure(CommandFailure failure, Consumer<LocalTransaction> inTransaction) {
        commands.receiveFailure(
            failure,
            tx -> {
              inTransaction.accept(tx);
              if (left.getAndDecrement() > 0) {
                throw new IllegalStateException("crash after the set-aside");
              }
            });
      }
    };
  }
}
