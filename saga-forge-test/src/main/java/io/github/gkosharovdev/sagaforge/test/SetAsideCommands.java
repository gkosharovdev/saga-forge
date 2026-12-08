package io.github.gkosharovdev.sagaforge.test;

import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.metadata.SagaMetadata;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperationResult;
import io.github.gkosharovdev.sagaforge.core.operations.MessageRejection;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorAction;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailureReaction;
import io.github.gkosharovdev.sagaforge.core.spi.OutgoingCommand;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.core.spi.store.DeliveryFailure;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageKind;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageQuery;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * The outbox commands the fixture gave up on, kept as a relay keeps them in its message store
 * ({@code specs/023-message-operations} data-model.md "Fixture"), so an operator can list,
 * redeliver and discard them. Only given-up commands are kept: the fixture stores no log of handled
 * messages. Each one is a {@link StoredMessage} whose id is the command id's value, as the
 * in-memory transport stores it, decided on by {@link StoredMessage}'s own refusal rules. Cleared
 * by {@code reset()}; the register is written outside any unit of work, so it does not roll back.
 */
final class SetAsideCommands {

  /** As the in-memory transport's relay names a final give-up. */
  static final String FINAL_FAILURE = "FINAL_FAILURE";

  /** As the in-memory transport's relay names an exhausted give-up. */
  static final String MAX_ATTEMPTS = "MAX_ATTEMPTS";

  private final Map<String, Entry> entries = new LinkedHashMap<>();
  private final Function<String, String> sagaTypes;
  private long nextPosition = 1;

  /**
   * @param sagaTypes the saga type of a saga id, or {@code null} if unknown; shown as the source
   *     saga of a saga-scoped command
   */
  SetAsideCommands(Function<String, String> sagaTypes) {
    this.sagaTypes = sagaTypes;
  }

  /** A kept command: the message an operator sees and what redelivery hands back. */
  record Entry(StoredMessage message, OutgoingCommand command, SagaMetadata metadata) {}

  /**
   * Keeps {@code command} as set aside, or sets a redelivered one aside again; a {@link
   * CommandFailureReaction#SENDER_REACTED} reaction recorded before is never downgraded.
   */
  synchronized StoredMessage setAside(
      OutgoingCommand command,
      SagaMetadata metadata,
      CommandSetAside setAside,
      String failureMessage,
      CommandFailureReaction reaction,
      Instant now) {
    String messageId = command.commandId().value();
    Entry existing = entries.get(messageId);
    StoredMessage before = existing == null ? null : existing.message();
    CommandFailureReaction kept =
        before != null && before.senderReaction() == CommandFailureReaction.SENDER_REACTED
            ? CommandFailureReaction.SENDER_REACTED
            : reaction;
    String sagaId = command.commandId().sagaScoped() ? command.commandId().sagaId() : null;
    String sagaType = sagaId == null ? null : sagaTypes.apply(sagaId);
    if (sagaType == null) {
      sagaId = null;
    }
    StoredMessage message =
        new StoredMessage(
            before == null ? nextPosition++ : before.position(),
            messageId,
            MessageKind.COMMAND,
            DomainTypes.builtIn().messageName(command.command().getClass()),
            command.command(),
            command.commandId(),
            null,
            sagaType,
            sagaId,
            before == null ? now : before.recordedAt(),
            MessageStatus.SET_ASIDE,
            setAside.attempts(),
            now,
            new DeliveryFailure(setAside.causeType(), failureMessage, now),
            null,
            null,
            null,
            setAside.classification() == FailureClassification.FINAL ? FINAL_FAILURE : MAX_ATTEMPTS,
            null,
            Map.of(),
            metadata,
            now,
            kept,
            before == null ? null : before.operatorAction());
    entries.put(messageId, new Entry(message, command, metadata));
    return message;
  }

  /** Marks a redelivered command consumed once it was handled; does nothing for any other id. */
  synchronized void consumed(String messageId, Instant now) {
    Entry entry = entries.get(messageId);
    if (entry != null && entry.message().status() == MessageStatus.UNCONSUMED) {
      entries.put(messageId, replaced(entry, consumedAt(entry.message(), now)));
    }
  }

  synchronized List<StoredMessage> query(MessageQuery query) {
    return entries.values().stream()
        .map(Entry::message)
        .filter(query::matches)
        .limit(query.limit())
        .map(message -> query.includePayload() ? message : message.withoutPayload())
        .toList();
  }

  synchronized Optional<StoredMessage> find(String messageId) {
    return Optional.ofNullable(entries.get(messageId)).map(Entry::message);
  }

  /**
   * Redelivers a set-aside command, unless {@link StoredMessage#redeliveryRefusal()} refuses it.
   *
   * @return the result and, if applied, the entry to hand back to the transport
   */
  synchronized Decision redeliver(String messageId, OperatorAction action, Instant now) {
    return decide(
        messageId, StoredMessage::redeliveryRefusal, message -> message.redelivered(action, now));
  }

  /** Discards a set-aside command, unless {@link StoredMessage#discardRefusal()} refuses it. */
  synchronized Decision discard(String messageId, OperatorAction action, Instant now) {
    return decide(
        messageId, StoredMessage::discardRefusal, message -> message.discarded(action, now));
  }

  /** What an operator write decided: the result, and the entry to deliver again if any. */
  record Decision(MessageOperationResult result, Optional<Entry> redelivery) {}

  private Decision decide(
      String messageId,
      Function<StoredMessage, Optional<MessageOperationResult.NotApplied>> refusal,
      Function<StoredMessage, StoredMessage> write) {
    Entry entry = entries.get(messageId);
    if (entry == null) {
      return new Decision(
          MessageOperationResult.NotApplied.of(MessageRejection.NOT_FOUND), Optional.empty());
    }
    Optional<MessageOperationResult.NotApplied> refused = refusal.apply(entry.message());
    if (refused.isPresent()) {
      return new Decision(refused.get(), Optional.empty());
    }
    Entry written = replaced(entry, write.apply(entry.message()));
    entries.put(messageId, written);
    return new Decision(
        new MessageOperationResult.Applied(written.message()),
        written.message().status() == MessageStatus.UNCONSUMED
            ? Optional.of(written)
            : Optional.empty());
  }

  synchronized void clear() {
    entries.clear();
    nextPosition = 1;
  }

  private static Entry replaced(Entry entry, StoredMessage message) {
    return new Entry(message, entry.command(), entry.metadata());
  }

  private static StoredMessage consumedAt(StoredMessage message, Instant now) {
    return new StoredMessage(
        message.position(),
        message.messageId(),
        message.kind(),
        message.payloadType(),
        message.payload(),
        message.commandId(),
        message.orderingKey(),
        message.sourceSagaType(),
        message.sourceSagaId(),
        message.recordedAt(),
        MessageStatus.CONSUMED,
        message.attempts(),
        message.nextAttemptAt(),
        message.lastFailure(),
        null,
        null,
        now,
        null,
        message.externalRef(),
        message.traceContext(),
        message.metadata(),
        null,
        message.senderReaction(),
        message.operatorAction());
  }
}
