package io.github.gkosharovdev.sagaforge.transport.inmemory;

import static io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import io.github.gkosharovdev.sagaforge.core.operations.MessageCursor;
import io.github.gkosharovdev.sagaforge.core.operations.MessageListing;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperationResult;
import io.github.gkosharovdev.sagaforge.core.operations.MessagePage;
import io.github.gkosharovdev.sagaforge.core.operations.MessageRejection;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorRequest;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingReport;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageKind;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import io.github.gkosharovdev.sagaforge.runtime.support.InMemoryTransactionBoundary;
import io.github.gkosharovdev.sagaforge.runtime.support.RecordingLogger;
import io.github.gkosharovdev.sagaforge.runtime.support.TelemetryAssertions;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.Unrouted;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.InMemoryMessageStore;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.PausingMessageStore;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.RecordingReceiver;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link MessageStoreQueries} as {@code MessageOperations} ({@code specs/023-message-operations}
 * contracts/message-operations-api.md): listing, reading one message, and the log line and counter
 * of each operator write.
 */
class MessageOperationsTest {

  private static final Duration WAIT = Duration.ofSeconds(5);
  private static final OperatorRequest REQUEST = new OperatorRequest("alice", "fixed-downstream");
  private static final AttributeKey<String> ACTION =
      AttributeKey.stringKey("saga_forge.message.action");
  private static final AttributeKey<String> RESULT =
      AttributeKey.stringKey("saga_forge.message.result");

  private final Set<String> failing = ConcurrentHashMap.newKeySet();
  private final InMemoryMessageStore log = new InMemoryMessageStore();
  private final RecordingLogger logger = new RecordingLogger();
  private final TelemetryAssertions telemetry = new TelemetryAssertions();
  private final InMemoryTransport transport =
      InMemoryTransport.builder()
          .messageStore(log)
          .transactions(new InMemoryTransactionBoundary())
          .settings(TransportHarness.FAST.withMaxAttempts(1))
          .openTelemetry(telemetry.openTelemetry())
          .logger((Logger) logger)
          .build();
  private final MessageStoreQueries operations = transport.queries();

  MessageOperationsTest() {
    transport.start(
        new RecordingReceiver(
            event -> {
              if (failing.contains(((Unrouted) event).orderId())) {
                throw new IllegalStateException("cannot handle " + event);
              }
              return new HandlingReport(event, List.of());
            }),
        null);
  }

  @AfterEach
  void stop() {
    transport.stop(Duration.ofSeconds(5));
  }

  /** Publishes {@code orderIds}, each failing until healed, and waits until all are set aside. */
  private void setAside(String... orderIds) {
    failing.addAll(List.of(orderIds));
    for (String orderId : orderIds) {
      transport.dispatcher().dispatch(new Unrouted(orderId));
    }
    await(
        () ->
            operations.list(MessageListing.builder().build()).messages().size() == orderIds.length,
        WAIT,
        "the messages to be set aside");
  }

  private String idOf(String orderId) {
    return log.all().stream()
        .filter(m -> ((Unrouted) m.payload()).orderId().equals(orderId))
        .findFirst()
        .orElseThrow()
        .messageId();
  }

  @Test
  @DisplayName("list: set-aside by default, filtered, paged in append order with a cursor")
  void listing() {
    transport.dispatcher().dispatch(new Unrouted("fine"));
    setAside("a", "b", "c");

    MessagePage first = operations.list(MessageListing.builder().limit(2).build());
    assertThat(first.messages())
        .extracting(m -> ((Unrouted) log.get(m.messageId()).payload()).orderId())
        .containsExactly("a", "b");
    assertThat(first.messages()).allSatisfy(m -> assertThat(m.hasPayload()).isFalse());
    assertThat(first.messages())
        .allSatisfy(
            m -> {
              assertThat(m.status()).isEqualTo(MessageStatus.SET_ASIDE);
              assertThat(m.setAsideAt()).isNotNull();
              assertThat(m.setAsideReason()).isEqualTo("MAX_ATTEMPTS");
            });
    MessageCursor next = first.next().orElseThrow();

    MessagePage second = operations.list(MessageListing.builder().limit(2).cursor(next).build());
    assertThat(second.messages()).extracting(StoredMessage::messageId).containsExactly(idOf("c"));
    assertThat(second.next()).isEmpty();

    assertThat(
            operations
                .list(MessageListing.builder().statuses(MessageStatus.CONSUMED).build())
                .messages())
        .extracting(StoredMessage::messageId)
        .containsExactly(idOf("fine"));
    assertThat(
            operations.list(MessageListing.builder().kind(MessageKind.COMMAND).build()).messages())
        .isEmpty();
    assertThat(
            operations
                .list(MessageListing.builder().payloadType(String.class.getName()).build())
                .messages())
        .isEmpty();
  }

  @Test
  @DisplayName("find: the message with its payload; empty for an unknown id; blank refused")
  void findOne() {
    setAside("a");

    assertThat(operations.find(idOf("a")))
        .hasValueSatisfying(m -> assertThat(m.payload()).isEqualTo(new Unrouted("a")));
    assertThat(operations.find("missing")).isEmpty();
    assertThatThrownBy(() -> operations.find(" ")).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("an applied redelivery is logged at INFO, counted, and wakes the relay")
  void redeliveryLoggedAndCounted() {
    setAside("a");
    failing.clear();

    MessageOperationResult result = operations.redeliver(idOf("a"), REQUEST);

    assertThat(result.applied()).isTrue();
    await(() -> log.get(idOf("a")).status() == MessageStatus.CONSUMED, WAIT, "the redelivery runs");
    assertThat(logger.byEvent("saga.transport.message.redelivered"))
        .singleElement()
        .satisfies(
            logged -> {
              assertThat(logged.level()).isEqualTo(Level.INFO);
              assertThat(logged.keys())
                  .containsEntry("message", idOf("a"))
                  .containsEntry("payloadType", Unrouted.class.getName())
                  .containsEntry("kind", "EVENT")
                  .containsEntry("operator", "alice")
                  .containsEntry("reason", "fixed-downstream")
                  .doesNotContainKey("sagaId");
            });
    assertThat(
            telemetry.counter(
                "saga_forge.message.operations",
                Attributes.of(ACTION, "redeliver", RESULT, "applied")))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("an applied discard is logged at INFO and counted; a refused write at DEBUG")
  void discardAndRefusal() {
    setAside("a");

    assertThat(operations.discard(idOf("a"), REQUEST).applied()).isTrue();
    MessageOperationResult again = operations.discard(idOf("a"), REQUEST);
    MessageOperationResult unknown = operations.redeliver("missing", REQUEST);

    assertThat(again)
        .isEqualTo(MessageOperationResult.NotApplied.wrongStatus(MessageStatus.CANCELLED));
    assertThat(unknown).isEqualTo(MessageOperationResult.NotApplied.of(MessageRejection.NOT_FOUND));
    assertThat(logger.byEvent("saga.transport.message.discarded")).singleElement();
    assertThat(logger.byEvent("saga.transport.message.operation.refused"))
        .extracting(logged -> logged.level(), logged -> logged.keys().get("result"))
        .containsExactly(tuple(Level.DEBUG, "wrong_status"), tuple(Level.DEBUG, "not_found"));
    assertThat(
            telemetry.counter(
                "saga_forge.message.operations",
                Attributes.of(ACTION, "discard", RESULT, "applied")))
        .isEqualTo(1);
    assertThat(
            telemetry.counter(
                "saga_forge.message.operations",
                Attributes.of(ACTION, "discard", RESULT, "wrong_status")))
        .isEqualTo(1);
    assertThat(
            telemetry.counter(
                "saga_forge.message.operations",
                Attributes.of(ACTION, "redeliver", RESULT, "not_found")))
        .isEqualTo(1);
    assertThat(log.get(idOf("a")).status()).isEqualTo(MessageStatus.CANCELLED);
  }

  @Test
  @DisplayName("a store without operator writes answers NOT_SUPPORTED")
  void notSupported() {
    InMemoryTransport plain =
        InMemoryTransport.builder()
            .messageStore(new PausingMessageStore(new InMemoryMessageStore()))
            .transactions(new InMemoryTransactionBoundary())
            .settings(TransportHarness.FAST)
            .build();

    assertThat(plain.queries().redeliver("m-1", REQUEST))
        .isEqualTo(MessageOperationResult.NotApplied.of(MessageRejection.NOT_SUPPORTED));
    assertThat(plain.queries().discard("m-1", REQUEST))
        .isEqualTo(MessageOperationResult.NotApplied.of(MessageRejection.NOT_SUPPORTED));
  }
}
