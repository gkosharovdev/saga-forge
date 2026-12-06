package io.github.gkosharovdev.sagaforge.transport.inmemory;

import io.github.gkosharovdev.sagaforge.core.operations.MessageListing;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperationResult;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperations;
import io.github.gkosharovdev.sagaforge.core.operations.MessagePage;
import io.github.gkosharovdev.sagaforge.core.operations.MessageRejection;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorAction;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorActionKind;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorRequest;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageQuery;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStore;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import io.github.gkosharovdev.sagaforge.transport.inmemory.internal.Relay;
import io.github.gkosharovdev.sagaforge.transport.inmemory.internal.TransportInstrumentation;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;

/**
 * Operator view of the message store ({@code specs/007-in-memory-transport} FR-022, FR-023):
 * queries, and since {@code specs/023-message-operations} the operator API {@link
 * MessageOperations}: list, redeliver and discard set-aside messages with the operator recorded.
 * Obtained from {@link InMemoryTransport#queries()}.
 */
public final class MessageStoreQueries implements MessageOperations {

  private final MessageStore messageStore;
  private final Relay relay;
  private final Clock clock;
  private final TransportInstrumentation instrumentation;

  MessageStoreQueries(
      MessageStore messageStore,
      Relay relay,
      Clock clock,
      TransportInstrumentation instrumentation) {
    this.messageStore = messageStore;
    this.relay = relay;
    this.clock = clock;
    this.instrumentation = instrumentation;
  }

  @Override
  public MessagePage list(MessageListing listing) {
    if (listing == null) {
      throw new IllegalArgumentException("listing must not be null");
    }
    return MessagePage.of(messageStore.query(listing.toQuery()), listing.limit());
  }

  @Override
  public Optional<StoredMessage> find(String messageId) {
    requireId(messageId);
    return messageStore.find(messageId);
  }

  @Override
  public MessageOperationResult redeliver(String messageId, OperatorRequest request) {
    return write(
        "redeliver",
        messageId,
        request,
        OperatorActionKind.REDELIVERED,
        (action, now) -> messageStore.redeliver(messageId, action, now));
  }

  @Override
  public MessageOperationResult discard(String messageId, OperatorRequest request) {
    return write(
        "discard",
        messageId,
        request,
        OperatorActionKind.DISCARDED,
        (action, now) -> messageStore.discard(messageId, action, now));
  }

  private MessageOperationResult write(
      String name,
      String messageId,
      OperatorRequest request,
      OperatorActionKind kind,
      BiFunction<OperatorAction, Instant, MessageOperationResult> store) {
    requireId(messageId);
    if (request == null) {
      throw new IllegalArgumentException("request must not be null");
    }
    Instant now = clock.instant();
    MessageOperationResult result;
    try {
      result = store.apply(OperatorAction.of(kind, request, now), now);
    } catch (UnsupportedOperationException unsupported) {
      result = MessageOperationResult.NotApplied.of(MessageRejection.NOT_SUPPORTED);
    }
    if (result.applied() && kind == OperatorActionKind.REDELIVERED) {
      relay.signal();
    }
    instrumentation.messageOperation(name, messageId, request, result);
    return result;
  }

  private static void requireId(String messageId) {
    if (messageId == null || messageId.isBlank()) {
      throw new IllegalArgumentException("messageId must not be blank");
    }
  }

  /**
   * @return the messages matching {@code query}, in position order
   */
  public List<StoredMessage> find(MessageQuery query) {
    if (query == null) {
      throw new IllegalArgumentException("query must not be null");
    }
    return messageStore.query(query);
  }

  /**
   * Delivers a set-aside message again, as if it were new (FR-023). Records no operator and does
   * not check the sending saga's reaction.
   *
   * @return {@code false} if no message with that id is set aside
   * @deprecated since 023, use {@link #redeliver(String, OperatorRequest)}, which records who and
   *     why and refuses a command whose saga already reacted to its failure
   */
  @Deprecated(since = "0.8.0")
  public boolean redeliver(String messageId) {
    if (messageId == null || messageId.isBlank()) {
      throw new IllegalArgumentException("messageId must not be blank");
    }
    boolean redelivered = messageStore.redeliver(messageId, clock.instant());
    if (redelivered) {
      relay.signal();
    }
    return redelivered;
  }

  /**
   * Counts per status (at most {@link MessageQuery#MAX_LIMIT} each) and the age of the oldest
   * unconsumed message.
   *
   * @return the summary
   */
  public Status status() {
    Map<MessageStatus, Integer> counts = new EnumMap<>(MessageStatus.class);
    Optional<Instant> oldest = Optional.empty();
    for (MessageStatus status : MessageStatus.values()) {
      List<StoredMessage> found =
          messageStore.query(
              MessageQuery.builder().statuses(status).limit(MessageQuery.MAX_LIMIT).build());
      counts.put(status, found.size());
      if (status == MessageStatus.UNCONSUMED && !found.isEmpty()) {
        oldest = Optional.of(found.get(0).recordedAt());
      }
    }
    Optional<Duration> age = oldest.map(at -> Duration.between(at, clock.instant()));
    return new Status(Map.copyOf(counts), age);
  }

  /**
   * @param counts messages per status, capped at {@link MessageQuery#MAX_LIMIT}
   * @param oldestUnconsumed age of the oldest unconsumed message, if any
   */
  public record Status(Map<MessageStatus, Integer> counts, Optional<Duration> oldestUnconsumed) {}
}
