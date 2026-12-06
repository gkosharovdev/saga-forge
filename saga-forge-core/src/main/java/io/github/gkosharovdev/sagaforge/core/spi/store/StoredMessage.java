package io.github.gkosharovdev.sagaforge.core.spi.store;

import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.metadata.SagaMetadata;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperationResult;
import io.github.gkosharovdev.sagaforge.core.operations.MessageRejection;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorAction;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorActionKind;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailureReaction;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * A message as stored in the {@link MessageStore}, returned by leases and queries ({@code
 * specs/007-in-memory-transport} data-model.md).
 *
 * <p>The canonical constructor throws {@link IllegalArgumentException} if a rule above is violated.
 *
 * @param position assigned at append, strictly increasing per log
 * @param messageId see {@link NewMessage#messageId()}; non-blank
 * @param kind non-null
 * @param payloadType non-blank
 * @param payload the decoded payload, or {@code null} when not loaded (a query without payload, an
 *     unreadable entry, or an interop delivery record before its publication is resolved)
 * @param commandId non-null if and only if {@code kind} is {@link MessageKind#COMMAND}
 * @param orderingKey may be {@code null}
 * @param sourceSagaType both or neither with {@code sourceSagaId}
 * @param sourceSagaId see {@code sourceSagaType}
 * @param recordedAt non-null
 * @param status non-null
 * @param attempts delivery attempts so far, counted at lease; not negative
 * @param nextAttemptAt not leasable before this time; non-null
 * @param lastFailure the latest failure; may be {@code null}
 * @param leasedBy the leaseholder; both or neither with {@code leasedUntil}
 * @param leasedUntil when the lease expires
 * @param consumedAt non-null if and only if {@code status} is {@link MessageStatus#CONSUMED} or
 *     {@link MessageStatus#CANCELLED} (then: when it was cancelled)
 * @param setAsideReason non-null if and only if {@code status} is {@link MessageStatus#SET_ASIDE}
 * @param externalRef in Spring Modulith interop mode the registry's publication identity; otherwise
 *     {@code null}
 * @param traceContext the producing unit of work's trace context; {@code null} becomes empty (010)
 * @param metadata the process metadata the message carries ({@code specs/019-process-metadata});
 *     {@code null} becomes empty
 * @param setAsideAt when it was set aside ({@code specs/023-message-operations}); {@code null} if
 *     it is not set aside, or was set aside by a store written before 023
 * @param senderReaction how the engine handled the failure report of a given-up outbox command
 *     (023); {@code null} for other messages and older rows; kept across a redelivery
 * @param operatorAction the latest operator action on it (023); {@code null} if none
 */
public record StoredMessage(
    long position,
    String messageId,
    MessageKind kind,
    String payloadType,
    Object payload,
    CommandId commandId,
    String orderingKey,
    String sourceSagaType,
    String sourceSagaId,
    Instant recordedAt,
    MessageStatus status,
    int attempts,
    Instant nextAttemptAt,
    DeliveryFailure lastFailure,
    String leasedBy,
    Instant leasedUntil,
    Instant consumedAt,
    String setAsideReason,
    String externalRef,
    Map<String, String> traceContext,
    SagaMetadata metadata,
    Instant setAsideAt,
    CommandFailureReaction senderReaction,
    OperatorAction operatorAction) {

  /**
   * Validates the components; a {@code null} {@code traceContext} becomes empty (010), a {@code
   * null} {@code metadata} too (019).
   */
  public StoredMessage {
    Checks.nonBlank(messageId, "messageId");
    Checks.nonNull(kind, "kind");
    Checks.nonBlank(payloadType, "payloadType");
    Checks.nonNull(recordedAt, "recordedAt");
    Checks.nonNull(status, "status");
    Checks.nonNull(nextAttemptAt, "nextAttemptAt");
    Checks.commandIdMatchesKind(kind, commandId);
    Checks.bothOrNeither(sourceSagaType, sourceSagaId, "sourceSagaType", "sourceSagaId");
    Checks.bothOrNeither(leasedBy, leasedUntil, "leasedBy", "leasedUntil");
    Checks.presentIff(
        status == MessageStatus.CONSUMED || status == MessageStatus.CANCELLED,
        consumedAt,
        "consumedAt",
        "status is CONSUMED or CANCELLED");
    Checks.presentIff(
        status == MessageStatus.SET_ASIDE, setAsideReason, "setAsideReason", "status is SET_ASIDE");
    if (attempts < 0) {
      throw new IllegalArgumentException("attempts must not be negative, but is " + attempts);
    }
    traceContext = traceContext == null ? Map.of() : Map.copyOf(traceContext);
    metadata = metadata == null ? SagaMetadata.empty() : metadata;
  }

  /** A message without the operator state of 023 (the 019 shape). */
  public StoredMessage(
      long position,
      String messageId,
      MessageKind kind,
      String payloadType,
      Object payload,
      CommandId commandId,
      String orderingKey,
      String sourceSagaType,
      String sourceSagaId,
      Instant recordedAt,
      MessageStatus status,
      int attempts,
      Instant nextAttemptAt,
      DeliveryFailure lastFailure,
      String leasedBy,
      Instant leasedUntil,
      Instant consumedAt,
      String setAsideReason,
      String externalRef,
      Map<String, String> traceContext,
      SagaMetadata metadata) {
    this(
        position,
        messageId,
        kind,
        payloadType,
        payload,
        commandId,
        orderingKey,
        sourceSagaType,
        sourceSagaId,
        recordedAt,
        status,
        attempts,
        nextAttemptAt,
        lastFailure,
        leasedBy,
        leasedUntil,
        consumedAt,
        setAsideReason,
        externalRef,
        traceContext,
        metadata,
        null,
        null,
        null);
  }

  /** A message without metadata (the 010 shape). */
  public StoredMessage(
      long position,
      String messageId,
      MessageKind kind,
      String payloadType,
      Object payload,
      CommandId commandId,
      String orderingKey,
      String sourceSagaType,
      String sourceSagaId,
      Instant recordedAt,
      MessageStatus status,
      int attempts,
      Instant nextAttemptAt,
      DeliveryFailure lastFailure,
      String leasedBy,
      Instant leasedUntil,
      Instant consumedAt,
      String setAsideReason,
      String externalRef,
      Map<String, String> traceContext) {
    this(
        position,
        messageId,
        kind,
        payloadType,
        payload,
        commandId,
        orderingKey,
        sourceSagaType,
        sourceSagaId,
        recordedAt,
        status,
        attempts,
        nextAttemptAt,
        lastFailure,
        leasedBy,
        leasedUntil,
        consumedAt,
        setAsideReason,
        externalRef,
        traceContext,
        SagaMetadata.empty());
  }

  /** A message without trace context (the 007 shape). */
  public StoredMessage(
      long position,
      String messageId,
      MessageKind kind,
      String payloadType,
      Object payload,
      CommandId commandId,
      String orderingKey,
      String sourceSagaType,
      String sourceSagaId,
      Instant recordedAt,
      MessageStatus status,
      int attempts,
      Instant nextAttemptAt,
      DeliveryFailure lastFailure,
      String leasedBy,
      Instant leasedUntil,
      Instant consumedAt,
      String setAsideReason,
      String externalRef) {
    this(
        position,
        messageId,
        kind,
        payloadType,
        payload,
        commandId,
        orderingKey,
        sourceSagaType,
        sourceSagaId,
        recordedAt,
        status,
        attempts,
        nextAttemptAt,
        lastFailure,
        leasedBy,
        leasedUntil,
        consumedAt,
        setAsideReason,
        externalRef,
        Map.of(),
        SagaMetadata.empty());
  }

  /**
   * A freshly appended, unconsumed message for {@code entry}.
   *
   * @param position the assigned position
   * @param entry the appended entry; non-null
   * @return the message with status {@link MessageStatus#UNCONSUMED}, no attempts, due at its
   *     {@code notBefore} or else its recording time
   */
  public static StoredMessage appended(long position, NewMessage entry) {
    return new StoredMessage(
        position,
        entry.messageId(),
        entry.kind(),
        entry.payloadType(),
        entry.payload(),
        entry.commandId(),
        entry.orderingKey(),
        entry.sourceSagaType(),
        entry.sourceSagaId(),
        entry.recordedAt(),
        MessageStatus.UNCONSUMED,
        0,
        entry.notBefore() != null ? entry.notBefore() : entry.recordedAt(),
        null,
        null,
        null,
        null,
        null,
        null,
        entry.traceContext(),
        entry.metadata());
  }

  /**
   * @param at when it was cancelled; non-null
   * @return this message, {@link MessageStatus#CANCELLED}
   */
  public StoredMessage cancelled(Instant at) {
    return new StoredMessage(
        position,
        messageId,
        kind,
        payloadType,
        payload,
        commandId,
        orderingKey,
        sourceSagaType,
        sourceSagaId,
        recordedAt,
        MessageStatus.CANCELLED,
        attempts,
        nextAttemptAt,
        lastFailure,
        null,
        null,
        at,
        null,
        externalRef,
        traceContext,
        metadata,
        setAsideAt,
        senderReaction,
        operatorAction);
  }

  /**
   * @return whether the payload is loaded
   */
  public boolean hasPayload() {
    return payload != null;
  }

  /**
   * @return this message without its payload
   */
  public StoredMessage withoutPayload() {
    return withPayload(null);
  }

  /**
   * @param newPayload the payload to carry, or {@code null}
   * @return this message carrying {@code newPayload}
   */
  public StoredMessage withPayload(Object newPayload) {
    return new StoredMessage(
        position,
        messageId,
        kind,
        payloadType,
        newPayload,
        commandId,
        orderingKey,
        sourceSagaType,
        sourceSagaId,
        recordedAt,
        status,
        attempts,
        nextAttemptAt,
        lastFailure,
        leasedBy,
        leasedUntil,
        consumedAt,
        setAsideReason,
        externalRef,
        traceContext,
        metadata,
        setAsideAt,
        senderReaction,
        operatorAction);
  }

  /**
   * @param newSetAsideAt see {@link #setAsideAt()}
   * @param newSenderReaction see {@link #senderReaction()}
   * @param newOperatorAction see {@link #operatorAction()}
   * @return this message with the given operator state ({@code specs/023-message-operations})
   */
  public StoredMessage withOperatorState(
      Instant newSetAsideAt,
      CommandFailureReaction newSenderReaction,
      OperatorAction newOperatorAction) {
    return new StoredMessage(
        position,
        messageId,
        kind,
        payloadType,
        payload,
        commandId,
        orderingKey,
        sourceSagaType,
        sourceSagaId,
        recordedAt,
        status,
        attempts,
        nextAttemptAt,
        lastFailure,
        leasedBy,
        leasedUntil,
        consumedAt,
        setAsideReason,
        externalRef,
        traceContext,
        metadata,
        newSetAsideAt,
        newSenderReaction,
        newOperatorAction);
  }

  /**
   * Why an operator may not redeliver this message, if not ({@code specs/023-message-operations}
   * contracts/message-store-spi.md rule 2): it is not set aside, or it is a saga-scoped command
   * whose sender reacted to its failure or whose reaction was not recorded.
   *
   * @return the refusal, or empty if a redelivery applies
   */
  public Optional<MessageOperationResult.NotApplied> redeliveryRefusal() {
    if (status != MessageStatus.SET_ASIDE) {
      return Optional.of(MessageOperationResult.NotApplied.wrongStatus(status));
    }
    if (kind != MessageKind.COMMAND || !commandId.sagaScoped()) {
      return Optional.empty();
    }
    if (senderReaction == CommandFailureReaction.IGNORED
        || senderReaction == CommandFailureReaction.ANNOUNCED) {
      return Optional.empty();
    }
    MessageRejection reason =
        senderReaction == CommandFailureReaction.SENDER_REACTED
            ? MessageRejection.SENDER_REACTED
            : MessageRejection.SENDER_REACTION_UNKNOWN;
    return Optional.of(new MessageOperationResult.NotApplied(reason, status, commandId.sagaId()));
  }

  /**
   * Why an operator may not discard this message, if not (023): it is not set aside.
   *
   * @return the refusal, or empty if a discard applies
   */
  public Optional<MessageOperationResult.NotApplied> discardRefusal() {
    return status == MessageStatus.SET_ASIDE
        ? Optional.empty()
        : Optional.of(MessageOperationResult.NotApplied.wrongStatus(status));
  }

  /**
   * @param action the operator's redelivery; non-null
   * @param now the due time; non-null
   * @return this message redelivered: unconsumed, no attempts, due at {@code now}, last failure and
   *     sender reaction kept, {@code action} recorded (023)
   */
  public StoredMessage redelivered(OperatorAction action, Instant now) {
    return new StoredMessage(
        position,
        messageId,
        kind,
        payloadType,
        payload,
        commandId,
        orderingKey,
        sourceSagaType,
        sourceSagaId,
        recordedAt,
        MessageStatus.UNCONSUMED,
        0,
        now,
        lastFailure,
        null,
        null,
        null,
        null,
        externalRef,
        traceContext,
        metadata,
        null,
        senderReaction,
        action);
  }

  /**
   * @param action the operator's discard; non-null
   * @param now the cancellation time; non-null
   * @return this message discarded: {@link MessageStatus#CANCELLED} at {@code now}, {@code action}
   *     recorded (023)
   */
  public StoredMessage discarded(OperatorAction action, Instant now) {
    return new StoredMessage(
        position,
        messageId,
        kind,
        payloadType,
        payload,
        commandId,
        orderingKey,
        sourceSagaType,
        sourceSagaId,
        recordedAt,
        MessageStatus.CANCELLED,
        attempts,
        nextAttemptAt,
        lastFailure,
        null,
        null,
        now,
        null,
        externalRef,
        traceContext,
        metadata,
        null,
        senderReaction,
        action);
  }

  /**
   * @return whether an operator discarded this message (023): its id is not free for a new append
   */
  public boolean isDiscarded() {
    return status == MessageStatus.CANCELLED
        && operatorAction != null
        && operatorAction.kind() == OperatorActionKind.DISCARDED;
  }
}
