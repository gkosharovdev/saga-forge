package io.github.gkosharovdev.sagaforge.transport.inmemory.internal;

import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.metadata.SagaMetadata;
import io.github.gkosharovdev.sagaforge.core.spi.LocalTransaction;
import io.github.gkosharovdev.sagaforge.core.spi.OutgoingCommand;
import io.github.gkosharovdev.sagaforge.core.spi.OutgoingMessages;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageKind;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStore;
import io.github.gkosharovdev.sagaforge.core.spi.store.NewMessage;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Maps outgoing messages to store entries ({@code specs/007-in-memory-transport} data-model.md,
 * research §1).
 */
final class LogAppender {

  private final DomainTypes domainTypes;
  private final OrderingKeys orderingKeys;
  private final Logger logger;
  private final TransportInstrumentation instrumentation;

  LogAppender(DomainTypes domainTypes, Logger logger, TransportInstrumentation instrumentation) {
    this.domainTypes = domainTypes;
    this.orderingKeys = new OrderingKeys(domainTypes);
    this.logger = logger;
    this.instrumentation = instrumentation;
  }

  /**
   * Appends {@code entries} in {@code tx} ({@code specs/021-sender-command-identity}
   * contracts/message-store-append-if-absent.md "The appender's split"): entries whose {@code
   * CommandId} is keyed through {@link MessageStore#appendIfAbsent}, the others through {@link
   * MessageStore#append}, as before. Each keyed entry the store already holds is reported ({@code
   * saga.command.duplicate}, {@code saga_forge.command.duplicates}) and not stored. Both appends
   * run in {@code tx}, so a rollback removes both.
   */
  void append(MessageStore store, LocalTransaction tx, List<NewMessage> entries) {
    List<NewMessage> unkeyed = new ArrayList<>(entries.size());
    List<NewMessage> keyed = new ArrayList<>();
    for (NewMessage entry : entries) {
      (isKeyed(entry) ? keyed : unkeyed).add(entry);
    }
    if (!unkeyed.isEmpty()) {
      store.append(tx, unkeyed);
    }
    if (keyed.isEmpty()) {
      return;
    }
    Set<String> skipped = store.appendIfAbsent(tx, keyed);
    for (NewMessage entry : keyed) {
      if (skipped.contains(entry.messageId())) {
        reportDuplicate(entry.commandId());
      }
    }
  }

  private static boolean isKeyed(NewMessage entry) {
    return entry.commandId() != null && entry.commandId().keyed();
  }

  private void reportDuplicate(CommandId id) {
    logger.log(
        Level.INFO,
        () ->
            "saga.command.duplicate commandType="
                + id.commandType()
                + " commandId="
                + id.value()
                + (id.sagaScoped() ? " sagaId=" + id.sagaId() : ""));
    instrumentation.commandDuplicate(id.commandType());
  }

  /**
   * One entry per event, in recording order, then one per outbox command, in send order, then one
   * per scheduled message ({@code specs/017-saga-deadlines}): its own id, no ordering key, held
   * back until its {@code notBefore}. Every entry carries the batch's metadata (019).
   */
  List<NewMessage> entries(OutgoingMessages batch, Instant now, Map<String, String> traceContext) {
    List<NewMessage> entries = new ArrayList<>(batch.events().size() + batch.commands().size());
    List<Object> events = batch.events();
    for (int index = 0; index < events.size(); index++) {
      Object event = events.get(index);
      entries.add(
          new NewMessage(
                  batch.unitOfWorkId() + ":" + index,
                  MessageKind.EVENT,
                  domainTypes.messageName(event.getClass()),
                  event,
                  null,
                  orderingKeys.ofEvent(event),
                  batch.sagaType(),
                  batch.sagaId(),
                  now,
                  traceContext)
              .withMetadata(batch.metadata()));
    }
    for (OutgoingCommand outgoing : batch.commands()) {
      Object command = outgoing.command();
      entries.add(
          new NewMessage(
                  outgoing.commandId().value(),
                  MessageKind.COMMAND,
                  domainTypes.messageName(command.getClass()),
                  command,
                  outgoing.commandId(),
                  orderingKeys.ofCommand(command, outgoing.commandId()),
                  batch.sagaType(),
                  batch.sagaId(),
                  now,
                  traceContext)
              .withMetadata(batch.metadata()));
    }
    batch
        .scheduled()
        .forEach(
            scheduled -> {
              Object payload = scheduled.payload();
              entries.add(
                  new NewMessage(
                          scheduled.messageId(),
                          scheduled.kind(),
                          domainTypes.messageName(payload.getClass()),
                          payload,
                          scheduled.commandId(),
                          null,
                          batch.sagaType(),
                          batch.sagaId(),
                          now,
                          traceContext,
                          scheduled.notBefore())
                      .withMetadata(batch.metadata()));
            });
    return entries;
  }

  /**
   * The entry of an event published outside any unit of work, with the metadata captured on the
   * publishing thread ({@code specs/019-process-metadata}).
   */
  NewMessage published(
      Object event, Instant now, Map<String, String> traceContext, SagaMetadata metadata) {
    return new NewMessage(
            UUID.randomUUID().toString(),
            MessageKind.EVENT,
            domainTypes.messageName(event.getClass()),
            event,
            null,
            orderingKeys.ofEvent(event),
            null,
            null,
            now,
            traceContext)
        .withMetadata(metadata);
  }
}
