package io.github.gkosharovdev.sagaforge.test;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.annotation.EndSaga;
import io.github.gkosharovdev.sagaforge.core.annotation.RetryPolicy;
import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaId;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaStep;
import io.github.gkosharovdev.sagaforge.core.annotation.StartSaga;
import io.github.gkosharovdev.sagaforge.core.command.CommandFailed;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.execution.harness.InMemorySagaContextStore;
import io.github.gkosharovdev.sagaforge.core.execution.harness.MapHandlerInstanceProvider;
import io.github.gkosharovdev.sagaforge.core.failure.ExceptionTypeClassifier;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifiers;
import io.github.gkosharovdev.sagaforge.core.outcome.SagaOutcome;
import io.github.gkosharovdev.sagaforge.core.spi.CommandInterceptor;
import io.github.gkosharovdev.sagaforge.core.spi.SagaInstance;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.runtime.support.InMemoryTransactionBoundary;
import io.github.gkosharovdev.sagaforge.runtime.support.TransactionalInMemoryStorageProvider;
import io.github.gkosharovdev.sagaforge.test.FixtureFailurePolicyTest.Invoice;
import io.github.gkosharovdev.sagaforge.test.FixtureFailurePolicyTest.InvoiceIssued;
import io.github.gkosharovdev.sagaforge.test.FixtureFailurePolicyTest.InvoicePaid;
import io.github.gkosharovdev.sagaforge.test.FixtureFailurePolicyTest.PartnerRejected;
import io.github.gkosharovdev.sagaforge.test.fixtures.Courier.CollectParcel;
import io.github.gkosharovdev.sagaforge.test.fixtures.Courier.CourierSaga;
import io.github.gkosharovdev.sagaforge.test.fixtures.Courier.CourierService;
import io.github.gkosharovdev.sagaforge.test.fixtures.Courier.DeliveryBooked;
import io.github.gkosharovdev.sagaforge.test.fixtures.Courier.PickupScheduled;
import io.github.gkosharovdev.sagaforge.transport.inmemory.InMemoryTransport;
import io.github.gkosharovdev.sagaforge.transport.inmemory.TransportSettings;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.InMemoryMessageStore;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The fixture classifies, budgets and announces a failing outbox command as the shipped runtime
 * over the in-memory transport does ({@code specs/022-outbox-failure-policy} tasks.md T053): same
 * stored instance (with the trigger's cause chain), committed commands, outcome events and {@code
 * CommandFailed} contents. The fixture's {@code outboxCommandAttempts} plays the transport's {@code
 * maxAttempts}.
 */
class FixtureFailurePolicyParityTest {

  private static final int ATTEMPTS = 3;
  private static final Duration WAIT = Duration.ofSeconds(10);
  private static final FailureClassifiers PARTNER_FINAL =
      FailureClassifiers.of(
          List.of(ExceptionTypeClassifier.builder().finalOn(PartnerRejected.class).build()));

  /** Three attempts with millisecond waits, whatever the global settings. */
  @Command(
      delivery = CommandDelivery.OUTBOX,
      retry =
          @RetryPolicy(
              maxAttempts = 2,
              initialBackoffMillis = 1,
              multiplier = 2.0,
              maxBackoffMillis = 4))
  record Settle(String invoiceId) {}

  /** A command sent outside any saga. */
  @Command(delivery = CommandDelivery.OUTBOX)
  record NotifyPartner(String partnerId) {}

  public static final class Handlers {
    @CommandHandler
    public void handle(Settle command) {
      // The interceptor decides.
    }

    @CommandHandler
    public void handle(NotifyPartner command) {
      // The interceptor decides.
    }
  }

  @Saga
  public static final class SettlementSaga {

    @SagaId private String sagaId;

    private CommandGateway commandGateway;

    @StartSaga
    @SagaStep(associationProperty = "invoiceId")
    public void issued(InvoiceIssued event) {
      commandGateway.send(new Settle(event.invoiceId()));
    }

    @EndSaga
    @SagaStep(associationProperty = "invoiceId")
    public void paid(InvoicePaid event) {
      // Terminal step.
    }
  }

  private record Sent(Object command, CommandId commandId) {}

  /** A {@code CommandFailed} without its random command id and event id. */
  private record Announced(String commandType, Object classification, Object causes, int attempts) {
    static Announced of(CommandFailed failed) {
      return new Announced(
          failed.commandType(), failed.classification(), failed.causes(), failed.attempts());
    }
  }

  private record Observed(
      SagaInstance instance,
      List<Sent> commands,
      List<SagaOutcome> outcomeEvents,
      List<Announced> announced) {}

  @Test
  @DisplayName("a classifier-final failure: one attempt, the same trigger and cause chain")
  void classifierFinal() {
    Observed fixture =
        throughFixture(
            SagaFixture.of(CourierSaga.class)
                .register(CourierService.class)
                .failureClassifiers(PARTNER_FINAL)
                .failCommand(CollectParcel.class, PartnerRejected::new),
            f -> {
              String sagaId = f.when(new DeliveryBooked("d-1")).result().results().get(0).sagaId();
              return new Run(sagaId, f.when(new PickupScheduled("d-1")).result());
            });
    Observed transport =
        throughTransport(
            List.of(CourierSaga.class, CourierService.class),
            new CourierService(),
            CollectParcel.class,
            runtime -> {
              String sagaId = runtime.receive(new DeliveryBooked("d-1")).results().get(0).sagaId();
              runtime.receive(new PickupScheduled("d-1"));
              return sagaId;
            });

    assertThat(fixture).isEqualTo(transport);
    assertThat(fixture.instance().status()).isEqualTo(SagaStatus.COMPENSATED);
  }

  @Test
  @DisplayName("a declared budget: its attempts, not the global ones, then the same compensation")
  void declaredBudget() {
    Observed fixture =
        throughFixture(
            SagaFixture.of(SettlementSaga.class)
                .register(Handlers.class)
                .failureClassifiers(PARTNER_FINAL)
                .failCommand(Settle.class, () -> new IllegalStateException("busy")),
            f -> {
              Then then = f.when(new InvoiceIssued("i-1"));
              return new Run(then.result().results().get(0).sagaId(), then.result());
            });
    Observed transport =
        throughTransport(
            List.of(SettlementSaga.class, Handlers.class, Invoice.class),
            new Handlers(),
            Settle.class,
            runtime -> runtime.receive(new InvoiceIssued("i-1")).results().get(0).sagaId());

    // The fixture's budget waits advance its clock; the transport sleeps and its clock stays, so
    // only the timestamps differ.
    assertThat(fixture.instance())
        .usingRecursiveComparison()
        .ignoringFieldsMatchingRegexes(".*[aA]t$")
        .isEqualTo(transport.instance());
    assertThat(fixture.commands()).isEqualTo(transport.commands());
    assertThat(fixture.outcomeEvents())
        .extracting(SagaOutcome::eventId)
        .isEqualTo(transport.outcomeEvents().stream().map(SagaOutcome::eventId).toList());
    assertThat(fixture.instance().compensationTrigger().failure().attempts()).isEqualTo(2);
  }

  @Test
  @DisplayName("a non-saga command given up on: the same CommandFailed contents")
  void commandFailed() {
    InMemorySagaInfrastructure infrastructure =
        InMemorySagaInfrastructure.builder()
            .outboxCommandAttempts(ATTEMPTS)
            .failureClassifiers(PARTNER_FINAL)
            .build();
    SagaRuntime attached =
        AttachedRuntime.start(
            infrastructure,
            new PartnerDesk(),
            SettlementSaga.class,
            Invoice.class,
            NotifyPartner.class);
    List<Announced> fixture =
        infrastructure
            .fixture(attached)
            .whenInvoking(() -> attached.commandGateway().send(new NotifyPartner("p-1")))
            .result()
            .commandFailures()
            .stream()
            .map(Announced::of)
            .toList();

    Observed transport =
        throughTransport(
            List.of(SettlementSaga.class, Handlers.class, Invoice.class),
            new Handlers(),
            NotifyPartner.class,
            runtime -> {
              runtime.commandGateway().send(new NotifyPartner("p-1"));
              return null;
            });

    assertThat(fixture).isEqualTo(transport.announced()).hasSize(1);
  }

  /** A handler host for the attached runtime that always rejects. */
  public static final class PartnerDesk {
    @CommandHandler
    public void handle(NotifyPartner command) {
      throw new PartnerRejected();
    }

    @CommandHandler
    public void handle(Settle command) {
      // Not sent here.
    }
  }

  private record Run(String sagaId, EventResult last) {}

  private static Observed throughFixture(
      SagaFixture.Builder builder, Function<SagaFixture, Run> scenario) {
    SagaFixture fixture = builder.outboxCommandAttempts(ATTEMPTS).build();
    Run run = scenario.apply(fixture);
    List<Sent> commands =
        fixture.commands().stream()
            .map(command -> new Sent(command.command(), command.commandId()))
            .toList();
    return new Observed(
        fixture.current(run.sagaId()).orElseThrow().stored(),
        commands,
        run.last().outcomeEvents(),
        run.last().commandFailures().stream().map(Announced::of).toList());
  }

  /**
   * The runtime over the in-memory transport with the same classifiers; {@code failing}'s commands
   * throw {@link PartnerRejected} when they are {@link NotifyPartner} or {@link CollectParcel},
   * else {@code IllegalStateException}.
   */
  private static Observed throughTransport(
      List<Class<?>> model,
      Object handlers,
      Class<?> failing,
      Function<SagaRuntime, String> scenario) {
    InMemoryTransactionBoundary boundary = new InMemoryTransactionBoundary();
    TransactionalInMemoryStorageProvider storage =
        new TransactionalInMemoryStorageProvider(boundary);
    InMemoryMessageStore log = new InMemoryMessageStore();
    FixtureClock clock = new FixtureClock(FixtureClock.DEFAULT_START);
    List<Sent> committed = new ArrayList<>();
    CommandInterceptor interceptor =
        invocation -> {
          if (failing.isInstance(invocation.command())) {
            throw invocation.command() instanceof Settle
                ? new IllegalStateException("busy")
                : new PartnerRejected();
          }
          Sent sent = new Sent(invocation.command(), invocation.commandId());
          boundary
              .current()
              .flatMap(tx -> tx.resource(InMemoryTransactionBoundary.Scope.class))
              .orElseThrow()
              .onCommit(() -> committed.add(sent));
        };
    InMemoryTransport transport =
        InMemoryTransport.builder()
            .messageStore(log)
            .transactions(boundary)
            .failureClassifiers(PARTNER_FINAL)
            .settings(
                TransportSettings.defaults()
                    .withWorkers(1)
                    .withMaxAttempts(ATTEMPTS)
                    .withBackoff(Duration.ofMillis(1), Duration.ofMillis(4))
                    .withPollInterval(Duration.ofMillis(10)))
            .build();
    AtomicInteger sagaIds = new AtomicInteger();
    AtomicInteger unitOfWorkIds = new AtomicInteger();
    SagaRuntime runtime =
        SagaRuntime.builder()
            .register(model.toArray(Class<?>[]::new))
            .register(failing)
            .storage(storage)
            .contextStore(new InMemorySagaContextStore())
            .transactions(boundary)
            .dispatcher(transport.dispatcher())
            .outbox(transport.outbox())
            .handlerInstances(new MapHandlerInstanceProvider().register(handlers))
            .clock(clock)
            .sagaIds(() -> "saga-" + sagaIds.incrementAndGet())
            .unitOfWorkIds(() -> "uow-" + unitOfWorkIds.incrementAndGet())
            .commandInterceptor(interceptor)
            .failureClassifiers(PARTNER_FINAL)
            .build();
    runtime.start();
    transport.start(runtime, runtime.commandReceiver());
    try {
      String sagaId = scenario.apply(runtime);
      TransportHarness.await(
          () ->
              !log.all().isEmpty()
                  && log.all().stream()
                      .allMatch(message -> message.status() != MessageStatus.UNCONSUMED)
                  && (sagaId == null
                      || storage.committed().findById(sagaId).orElseThrow().status()
                          != SagaStatus.COMPENSATING),
          WAIT,
          "a quiet log and no compensation running");
      List<SagaOutcome> outcomeEvents =
          log.all().stream()
              .map(message -> message.payload())
              .filter(SagaOutcome.class::isInstance)
              .map(SagaOutcome.class::cast)
              .toList();
      List<Announced> announced =
          log.all().stream()
              .map(message -> message.payload())
              .filter(CommandFailed.class::isInstance)
              .map(CommandFailed.class::cast)
              .map(Announced::of)
              .toList();
      return new Observed(
          sagaId == null ? null : storage.committed().findById(sagaId).orElseThrow(),
          List.copyOf(committed),
          outcomeEvents,
          announced);
    } finally {
      transport.stop(Duration.ofSeconds(5));
    }
  }
}
