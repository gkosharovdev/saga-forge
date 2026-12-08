package io.github.gkosharovdev.sagaforge.spring.modulith;

import io.github.gkosharovdev.sagaforge.core.spi.LocalTransaction;
import io.github.gkosharovdev.sagaforge.core.spi.model.MessageTypes;
import io.github.gkosharovdev.sagaforge.core.spi.store.DeliveryFailure;
import io.github.gkosharovdev.sagaforge.core.spi.store.LeaderElection;
import io.github.gkosharovdev.sagaforge.core.spi.store.LeaderLease;
import io.github.gkosharovdev.sagaforge.core.spi.store.LeasedMessages;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageQuery;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStore;
import io.github.gkosharovdev.sagaforge.core.spi.store.NewMessage;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import io.github.gkosharovdev.sagaforge.core.spi.store.UnreadableMessageException;
import io.github.gkosharovdev.sagaforge.storage.postgres.PostgresMessageStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.modulith.events.core.EventPublicationRepository;
import org.springframework.modulith.events.core.EventSerializer;
import org.springframework.modulith.events.core.PublicationTargetIdentifier;
import org.springframework.modulith.events.core.TargetEventPublication;

/**
 * Spring Modulith interop ({@code specs/007-in-memory-transport} FR-028, FR-028a, research §10):
 * the messages live in Spring Modulith's event publication registry, under one target identifier no
 * listener has, and Saga Forge keeps its delivery records (attempts, failures, set-aside, order)
 * beside them in {@code saga_message_store} with no payload.
 *
 * <p>Uses the registry only to store, list, complete, fail and purge publications, all by
 * publication identity ({@link EventPublicationRepository}); everything else delegates to the
 * {@link PostgresMessageStore}. The registry and the delivery records are written in the same
 * Spring transaction.
 */
public final class ModulithMessageStore implements MessageStore {

  /** The registry target identifier of Saga Forge's messages; no listener is registered for it. */
  public static final PublicationTargetIdentifier TARGET =
      PublicationTargetIdentifier.of("io.github.gkosharovdev.sagaforge.transport");

  private final EventPublicationRepository registry;
  private final EventSerializer serializer;
  private final PostgresMessageStore records;
  private final ClassLoader payloadClassLoader;
  private final MessageTypes messageTypes;
  private final Clock clock;

  public ModulithMessageStore(
      EventPublicationRepository registry,
      EventSerializer serializer,
      PostgresMessageStore records,
      ClassLoader payloadClassLoader,
      Clock clock) {
    this(registry, serializer, records, payloadClassLoader, MessageTypes.none(), clock);
  }

  /**
   * A store that reads payload types through {@code messageTypes} ({@code
   * specs/024-stable-message-names}).
   */
  public ModulithMessageStore(
      EventPublicationRepository registry,
      EventSerializer serializer,
      PostgresMessageStore records,
      ClassLoader payloadClassLoader,
      MessageTypes messageTypes,
      Clock clock) {
    this.registry = registry;
    this.serializer = serializer;
    this.records = records;
    this.payloadClassLoader = payloadClassLoader;
    this.messageTypes = messageTypes;
    this.clock = clock;
  }

  @Override
  public void append(LocalTransaction tx, List<NewMessage> entries) {
    refuseScheduled(entries);
    for (NewMessage entry : entries) {
      TargetEventPublication publication =
          registry.create(TargetEventPublication.of(envelopeOf(entry), TARGET, clock.instant()));
      records.appendDeliveryRecord(tx, entry, publication.getIdentifier().toString());
    }
  }

  /**
   * Appends each entry whose id is not in the delivery records yet ({@code
   * specs/021-sender-command-identity} research R11): the publication's identity is assigned when
   * it is built, so the delivery record goes in first and the registry publication is created only
   * for a record that was inserted. The registry therefore never holds a publication without a
   * record.
   */
  @Override
  public Set<String> appendIfAbsent(LocalTransaction tx, List<NewMessage> entries) {
    refuseScheduled(entries);
    Set<String> skipped = new LinkedHashSet<>();
    for (NewMessage entry : entries) {
      TargetEventPublication publication =
          TargetEventPublication.of(envelopeOf(entry), TARGET, clock.instant());
      if (records.appendDeliveryRecordIfAbsent(tx, entry, publication.getIdentifier().toString())) {
        registry.create(publication);
      } else {
        skipped.add(entry.messageId());
      }
    }
    return skipped;
  }

  /**
   * Spring Modulith interop keeps no due times ({@code specs/017-saga-deadlines} D5), so nothing it
   * stores can be rescheduled.
   */
  @Override
  public boolean reschedule(LocalTransaction tx, String messageId, Instant notBefore, Instant at) {
    throw new UnsupportedOperationException(
        "Spring Modulith interop cannot reschedule message "
            + messageId
            + ": the event publication registry has no 'not before'."
            + " Deadlines and scheduled commands need Saga Forge's own message log"
            + " (saga-forge.transport.modulith-interop=false); see specs/017-saga-deadlines D5");
  }

  private static void refuseScheduled(List<NewMessage> entries) {
    entries.stream()
        .filter(NewMessage::isScheduled)
        .findFirst()
        .ifPresent(
            entry -> {
              throw new UnsupportedOperationException(
                  "Spring Modulith interop cannot store message "
                      + entry.messageId()
                      + " with a due time: the event publication registry has no 'not before'."
                      + " Deadlines and scheduled commands need Saga Forge's own message log"
                      + " (saga-forge.transport.modulith-interop=false); see specs/017-saga-deadlines D5");
            });
  }

  private SagaForgeEnvelope envelopeOf(NewMessage entry) {
    return new SagaForgeEnvelope(
        entry.messageId(),
        entry.kind().name(),
        entry.payloadType(),
        String.valueOf(serializer.serialize(entry.payload())));
  }

  /** The leadership of the delivery records' store: one leader for both (013 research R10). */
  @Override
  public LeaderElection leaderElection() {
    return records.leaderElection();
  }

  /** Fenced by the delivery records' store, which leases first. */
  @Override
  public LeasedMessages lease(LeaderLease leader, Instant now, Duration leaseDuration, int limit) {
    LeasedMessages leased = records.lease(leader, now, leaseDuration, limit);
    if (leased.readable().isEmpty()) {
      return leased;
    }
    Map<String, SagaForgeEnvelope> envelopes =
        registry.findIncompletePublications().stream()
            .filter(p -> p.isIdentifiedBy(TARGET) && p.getEvent() instanceof SagaForgeEnvelope)
            .collect(
                Collectors.toMap(
                    p -> p.getIdentifier().toString(),
                    p -> (SagaForgeEnvelope) p.getEvent(),
                    (a, b) -> a));
    List<StoredMessage> readable = new ArrayList<>();
    List<UnreadableMessageException> unreadable = new ArrayList<>(leased.unreadable());
    for (StoredMessage message : leased.readable()) {
      SagaForgeEnvelope envelope = envelopes.get(message.externalRef());
      try {
        if (envelope == null) {
          throw new IllegalStateException(
              "PUBLICATION_MISSING: no incomplete registry publication " + message.externalRef());
        }
        Class<?> type = messageTypes.resolve(envelope.payloadType(), payloadClassLoader);
        readable.add(message.withPayload(serializer.deserialize(envelope.payload(), type)));
      } catch (ClassNotFoundException | RuntimeException e) {
        unreadable.add(new UnreadableMessageException(message, e));
      }
    }
    return new LeasedMessages(readable, unreadable);
  }

  @Override
  public Set<String> renew(String consumerId, Collection<String> messageIds, Instant until) {
    return records.renew(consumerId, messageIds, until);
  }

  @Override
  public void markConsumed(String consumerId, String messageId, Instant at) {
    String publication = publicationOf(messageId);
    records.markConsumed(consumerId, messageId, at);
    registry.markCompleted(UUID.fromString(publication), at);
  }

  @Override
  public void markConsumed(LocalTransaction tx, String consumerId, String messageId, Instant at) {
    String publication = publicationOf(messageId);
    records.markConsumed(tx, consumerId, messageId, at);
    registry.markCompleted(UUID.fromString(publication), at);
  }

  @Override
  public void recordFailure(
      String consumerId, String messageId, DeliveryFailure failure, Instant nextAttemptAt) {
    records.recordFailure(consumerId, messageId, failure, nextAttemptAt);
  }

  @Override
  public void setAside(
      String consumerId, String messageId, DeliveryFailure failure, String reason) {
    String publication = publicationOf(messageId);
    records.setAside(consumerId, messageId, failure, reason);
    registry.markFailed(UUID.fromString(publication));
  }

  @Override
  public void setAside(
      LocalTransaction tx,
      String consumerId,
      String messageId,
      DeliveryFailure failure,
      String reason) {
    String publication = publicationOf(messageId);
    records.setAside(tx, consumerId, messageId, failure, reason);
    registry.markFailed(UUID.fromString(publication));
  }

  @Override
  public void release(String consumerId) {
    records.release(consumerId);
  }

  @Override
  public List<StoredMessage> query(MessageQuery query) {
    List<StoredMessage> found =
        records.query(
            new MessageQuery(
                query.statuses(),
                query.sourceSagaType(),
                query.sourceSagaId(),
                query.orderingKey(),
                query.payloadType(),
                query.limit(),
                false));
    if (!query.includePayload()) {
      return found;
    }
    Map<String, TargetEventPublication> all =
        registry.findIncompletePublications().stream()
            .filter(p -> p.isIdentifiedBy(TARGET))
            .collect(
                Collectors.toMap(
                    p -> p.getIdentifier().toString(), Function.identity(), (a, b) -> a));
    all.putAll(
        registry.findCompletedPublications().stream()
            .filter(p -> p.isIdentifiedBy(TARGET))
            .collect(
                Collectors.toMap(
                    p -> p.getIdentifier().toString(), Function.identity(), (a, b) -> a)));
    List<StoredMessage> withPayload = new ArrayList<>();
    for (StoredMessage message : found) {
      TargetEventPublication publication = all.get(message.externalRef());
      if (publication == null || !(publication.getEvent() instanceof SagaForgeEnvelope envelope)) {
        continue;
      }
      try {
        Class<?> type = messageTypes.resolve(envelope.payloadType(), payloadClassLoader);
        withPayload.add(message.withPayload(serializer.deserialize(envelope.payload(), type)));
      } catch (ClassNotFoundException | RuntimeException unreadable) {
        // Left out: a diagnostic query never fails on an unreadable payload.
      }
    }
    return withPayload;
  }

  /** Spring Modulith interop keeps no due times ({@code specs/017-saga-deadlines} D5). */
  @Override
  public boolean supportsScheduling() {
    return false;
  }

  @Override
  public boolean redeliver(String messageId, Instant now) {
    return records.redeliver(messageId, now);
  }

  @Override
  public int purgeConsumed(Instant cutoff, int batchSize) {
    int purged = records.purgeConsumed(cutoff, batchSize);
    registry.deleteCompletedPublicationsBefore(cutoff);
    return purged;
  }

  private String publicationOf(String messageId) {
    return records
        .externalRef(messageId)
        .orElseThrow(
            () -> new IllegalStateException("no delivery record for message " + messageId));
  }
}
