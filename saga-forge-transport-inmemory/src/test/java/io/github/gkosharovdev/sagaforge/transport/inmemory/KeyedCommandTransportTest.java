package io.github.gkosharovdev.sagaforge.transport.inmemory;

import static io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness.await;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import io.github.gkosharovdev.sagaforge.core.command.ScheduledCommandId;
import io.github.gkosharovdev.sagaforge.core.execution.harness.InMemorySagaContextStore;
import io.github.gkosharovdev.sagaforge.core.execution.harness.MapHandlerInstanceProvider;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.runtime.support.InMemoryTransactionBoundary;
import io.github.gkosharovdev.sagaforge.runtime.support.RecordingLogger;
import io.github.gkosharovdev.sagaforge.runtime.support.TelemetryAssertions;
import io.github.gkosharovdev.sagaforge.runtime.support.TransactionalInMemoryStorageProvider;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.BillingSaga;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.CardService;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.ChargeCard;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.InMemoryMessageStore;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Keyed commands through the in-memory transport and the runtime: a redelivered sender stores one
 * message and its handler runs once (specs/021-sender-command-identity spec.md US1 to US3; tasks.md
 * T017, T024, T032).
 */
class KeyedCommandTransportTest {

  private static final Duration WAIT = Duration.ofSeconds(5);
  private static final IdempotencyKey KEY = IdempotencyKey.of("request-42");
  private static final String KEYED_ID = CommandId.keyed(ChargeCard.class, KEY).value();

  private final InMemoryTransactionBoundary boundary = new InMemoryTransactionBoundary();
  private final TransactionalInMemoryStorageProvider storage =
      new TransactionalInMemoryStorageProvider(boundary);
  private final InMemoryMessageStore log = new InMemoryMessageStore();
  private final CardService cards = new CardService();
  private final RecordingLogger logger = new RecordingLogger();
  private final TelemetryAssertions telemetry = new TelemetryAssertions();
  private InMemoryTransport transport;
  private SagaRuntime runtime;

  KeyedCommandTransportTest() {
    assemble();
  }

  /** A fresh runtime and transport over the same storage and log, as a restarted process. */
  private void assemble() {
    transport =
        InMemoryTransport.builder()
            .messageStore(log)
            .transactions(boundary)
            .settings(TransportHarness.FAST)
            .logger(logger)
            .openTelemetry(telemetry.openTelemetry())
            .build();
    runtime =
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
  }

  private void start() {
    transport.start(runtime, runtime.commandReceiver());
  }

  @AfterEach
  void stop() {
    transport.stop(Duration.ofSeconds(5));
  }

  private void send() {
    runtime.commandGateway().send(new ChargeCard("i-1"), KEY);
  }

  private List<StoredMessage> charges() {
    return log.all().stream()
        .filter(message -> message.payloadType().equals(ChargeCard.class.getName()))
        .toList();
  }

  private StoredMessage charge() {
    return log.get(KEYED_ID);
  }

  private void awaitCharges(int count) {
    await(() -> cards.charges().size() >= count, WAIT, count + " charge(s)");
    await(
        () -> charges().stream().allMatch(m -> m.status() != MessageStatus.UNCONSUMED),
        WAIT,
        "the charges to be consumed");
  }

  private long duplicatesCounted() {
    return telemetry.counter(
        "saga_forge.command.duplicates",
        Attributes.of(
            AttributeKey.stringKey("saga_forge.command.type"), ChargeCard.class.getName()));
  }

  // ----- US1

  @Test
  @DisplayName(
      "US1 (1): sent three times, a keyed outbox command is stored once and handled once;"
          + " two duplicates are logged and counted")
  void sequentialRepeats() {
    send();
    send();
    send();

    assertThat(charges()).singleElement().extracting(StoredMessage::messageId).isEqualTo(KEYED_ID);
    assertThat(logger.byEvent("saga.command.duplicate"))
        .hasSize(2)
        .allSatisfy(
            logged -> {
              assertThat(logged.keys()).containsEntry("commandType", ChargeCard.class.getName());
              assertThat(logged.keys()).containsEntry("commandId", KEYED_ID);
              assertThat(logged.keys()).doesNotContainKey("sagaId");
            });
    assertThat(duplicatesCounted()).isEqualTo(2);

    start();
    awaitCharges(1);
    assertThat(cards.charges()).hasSize(1);
  }

  @Test
  @DisplayName("US1 (2): two concurrent senders store one message and neither fails")
  void concurrentSenders() throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      CountDownLatch go = new CountDownLatch(1);
      Future<?> first =
          pool.submit(
              () -> {
                go.await();
                send();
                return null;
              });
      Future<?> second =
          pool.submit(
              () -> {
                go.await();
                send();
                return null;
              });
      go.countDown();
      first.get(10, TimeUnit.SECONDS);
      second.get(10, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }

    assertThat(charges()).hasSize(1);
    start();
    awaitCharges(1);
    assertThat(cards.charges()).hasSize(1);
  }

  @Test
  @DisplayName(
      "US1 (3, 4): resent after it was handled nothing is stored; after the retention sweep removed"
          + " it, it is stored and handled again")
  void afterConsumptionAndRetention() {
    start();
    send();
    awaitCharges(1);

    send();
    assertThat(charges()).hasSize(1);
    assertThat(charge().status()).isEqualTo(MessageStatus.CONSUMED);

    log.purgeConsumed(Instant.now().plusSeconds(60), 100);
    assertThat(charges()).isEmpty();
    send();
    awaitCharges(2);
    assertThat(cards.charges()).hasSize(2);
  }

  // ----- US2

  @Test
  @DisplayName(
      "US2: retried by the relay, the handler sees the same CommandId, the keyed value, each time")
  void sameIdentityAcrossRelayRetry() {
    cards.failNext(1);
    start();
    send();

    awaitCharges(2);
    assertThat(cards.charges())
        .extracting(charge -> charge.commandId().value())
        .containsExactly(KEYED_ID, KEYED_ID);
    assertThat(cards.charges().get(0).commandId())
        .isEqualTo(CommandId.keyed(ChargeCard.class, KEY));
  }

  @Test
  @DisplayName("US2: stored before a restart, it is handled after it with the keyed identity")
  void sameIdentityAfterRestart() {
    send();
    transport.stop(Duration.ofSeconds(5));
    assemble();
    start();

    awaitCharges(1);
    assertThat(cards.charges())
        .singleElement()
        .satisfies(charge -> assertThat(charge.commandId().value()).isEqualTo(KEYED_ID));
  }

  // ----- US3

  @Test
  @DisplayName(
      "US3 (1, 2, 6): scheduled three times it is stored once with one handle; rescheduled to the"
          + " past it runs once")
  void scheduleThreeTimesThenReschedule() {
    Instant inAnHour = Instant.now().plus(Duration.ofHours(1));
    ScheduledCommandId first =
        runtime.commandGateway().schedule(new ChargeCard("i-1"), inAnHour, KEY);
    ScheduledCommandId second =
        runtime.commandGateway().schedule(new ChargeCard("i-1"), inAnHour.plusSeconds(5), KEY);
    ScheduledCommandId third =
        runtime.commandGateway().schedule(new ChargeCard("i-1"), inAnHour.plusSeconds(9), KEY);

    assertThat(List.of(first, second, third))
        .containsOnly(ScheduledCommandId.of(ChargeCard.class, KEY));
    assertThat(charges()).hasSize(1);
    assertThat(charge().nextAttemptAt()).isEqualTo(inAnHour);

    Instant later = inAnHour.plus(Duration.ofHours(1));
    assertThat(runtime.commandGateway().reschedule(first, later)).isTrue();
    assertThat(charge().nextAttemptAt()).isEqualTo(later);

    start();
    assertThat(runtime.commandGateway().reschedule(first, Instant.now().minusSeconds(1))).isTrue();
    awaitCharges(1);
    assertThat(cards.charges()).hasSize(1);
    assertThat(runtime.commandGateway().reschedule(first, later)).isFalse();
    assertThat(runtime.commandGateway().cancel(first)).isFalse();
  }

  @Test
  @DisplayName(
      "US3 (3), SF-26: cancelled by key it never runs; a later keyed schedule of the same key"
          + " stores it again and it runs once")
  void cancelByKey() throws InterruptedException {
    Instant soon = Instant.now().plusMillis(200);
    runtime.commandGateway().schedule(new ChargeCard("i-1"), soon, KEY);

    assertThat(runtime.commandGateway().cancel(ScheduledCommandId.of(ChargeCard.class, KEY)))
        .isTrue();
    ScheduledCommandId again = runtime.commandGateway().schedule(new ChargeCard("i-1"), soon, KEY);
    assertThat(again).isEqualTo(ScheduledCommandId.of(ChargeCard.class, KEY));
    runtime.commandGateway().schedule(new ChargeCard("i-1"), soon, KEY);
    start();
    Thread.sleep(500);

    assertThat(charges())
        .singleElement()
        .extracting(StoredMessage::status)
        .isEqualTo(MessageStatus.CONSUMED);
    assertThat(cards.charges()).hasSize(1);
  }

  @Test
  @DisplayName("US3 (5): a keyed send then a keyed schedule of the same type and key store one")
  void sendThenSchedule() {
    send();
    ScheduledCommandId handle =
        runtime
            .commandGateway()
            .schedule(new ChargeCard("i-1"), Instant.now().plusSeconds(60), KEY);

    assertThat(handle.value()).isEqualTo(KEYED_ID);
    assertThat(charges()).singleElement().satisfies(m -> assertThat(m.attempts()).isZero());
    assertThat(runtime.commandGateway().reschedule(handle, Instant.now())).isFalse();
  }
}
