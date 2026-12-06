package io.github.gkosharovdev.sagaforge.test;

import io.github.gkosharovdev.sagaforge.core.operations.MessageListing;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperationResult;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperations;
import io.github.gkosharovdev.sagaforge.core.operations.MessagePage;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorAction;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorActionKind;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorRequest;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The fixture's {@link MessageOperations} ({@code specs/023-message-operations}): over the commands
 * the loop-back transport gave up on, decided by the same refusal rules as the message stores. A
 * redelivery hands the command back to the transport and drains, so it is handled (or set aside
 * again) before the call returns, as a relay signalled by the redelivery would.
 */
final class FixtureMessageOperations implements MessageOperations {

  private final LoopBackTransport transport;
  private final Supplier<Instant> now;
  private final Runnable drain;

  FixtureMessageOperations(LoopBackTransport transport, Supplier<Instant> now, Runnable drain) {
    this.transport = transport;
    this.now = now;
    this.drain = drain;
  }

  @Override
  public MessagePage list(MessageListing listing) {
    if (listing == null) {
      throw new IllegalArgumentException("listing must not be null");
    }
    return MessagePage.of(transport.setAsideCommands().query(listing.toQuery()), listing.limit());
  }

  @Override
  public Optional<StoredMessage> find(String messageId) {
    requireId(messageId);
    return transport.setAsideCommands().find(messageId);
  }

  @Override
  public MessageOperationResult redeliver(String messageId, OperatorRequest request) {
    requireArguments(messageId, request);
    Instant at = now.get();
    SetAsideCommands.Decision decision =
        transport
            .setAsideCommands()
            .redeliver(
                messageId, OperatorAction.of(OperatorActionKind.REDELIVERED, request, at), at);
    decision
        .redelivery()
        .ifPresent(
            entry -> {
              transport.redeliver(entry);
              drain.run();
            });
    return decision.result();
  }

  @Override
  public MessageOperationResult discard(String messageId, OperatorRequest request) {
    requireArguments(messageId, request);
    Instant at = now.get();
    return transport
        .setAsideCommands()
        .discard(messageId, OperatorAction.of(OperatorActionKind.DISCARDED, request, at), at)
        .result();
  }

  private static void requireArguments(String messageId, OperatorRequest request) {
    requireId(messageId);
    if (request == null) {
      throw new IllegalArgumentException("request must not be null");
    }
  }

  private static void requireId(String messageId) {
    if (messageId == null || messageId.isBlank()) {
      throw new IllegalArgumentException("messageId must not be blank");
    }
  }
}
