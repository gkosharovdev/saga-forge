package io.github.gkosharovdev.sagaforge.core.spi.store;

import io.github.gkosharovdev.sagaforge.core.operations.MessageOperationResult;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorAction;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailureReaction;
import io.github.gkosharovdev.sagaforge.core.spi.LocalTransaction;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The durable, ordered log behind a transactional outbox ({@code specs/007-in-memory-transport}
 * FR-001 to FR-023, data-model.md). Storage-agnostic: implemented by storage modules ({@code
 * PostgresMessageStore}) and decorated in Spring Modulith interop mode; used by transports.
 *
 * <h2>Transactions</h2>
 *
 * <p>Methods taking a {@link LocalTransaction} run in it and use its resources (for JDBC, {@code
 * tx.resource(Connection.class)}). Every other method runs in a short transaction of its own.
 *
 * <h2>Leasable</h2>
 *
 * <p>A message is leasable when it is {@link MessageStatus#UNCONSUMED}, not leased or its lease
 * expired, due ({@code nextAttemptAt <= now}), and no {@code UNCONSUMED} message with the same
 * non-null ordering key has a lower position. {@link MessageStatus#SET_ASIDE} messages do not block
 * their key.
 *
 * <h2>Leadership</h2>
 *
 * <p>Several application instances may share one store, but only one relay delivers: the one
 * holding the store's {@link LeaderLease} ({@link #leaderElection()}). {@link #lease} is fenced by
 * that lease's token in the same transaction ({@code specs/013-active-standby-relay} FR-008). Every
 * other method may be called by any instance, leader or not.
 *
 * <h2>Leaseholder writes</h2>
 *
 * <p>{@code markConsumed}, {@code recordFailure} and {@code setAside} apply only if {@code
 * consumerId} still holds the message's lease; otherwise they write nothing and throw {@link
 * LeaseLostException}.
 */
public interface MessageStore {

  /**
   * Appends {@code entries} in {@code tx}, assigning increasing positions in list order. They
   * become leasable when {@code tx} commits and vanish if it rolls back.
   *
   * @throws DuplicateMessageException if a {@code messageId} is already in the store
   */
  void append(LocalTransaction tx, List<NewMessage> entries);

  /**
   * The leader election of this store, whose current lease fences {@link #lease}.
   *
   * @return the election; the same instance on every call
   */
  LeaderElection leaderElection();

  /**
   * In one transaction: checks that {@code leader} is this store's current leadership and has not
   * expired at {@code now}, then reserves up to {@code limit} leasable messages, in position order,
   * for {@code leader.holderId()} until {@code now + leaseDuration}, and counts one delivery
   * attempt for each. A takeover cannot interleave with a lease: it waits for it, or the lease sees
   * it.
   *
   * @throws LeadershipLostException if {@code leader} is not current at {@code now}; nothing was
   *     leased
   */
  LeasedMessages lease(LeaderLease leader, Instant now, Duration leaseDuration, int limit);

  /**
   * Extends to {@code until} the leases {@code consumerId} still holds among {@code messageIds}.
   *
   * @return the ids whose lease {@code consumerId} no longer holds
   */
  Set<String> renew(String consumerId, Collection<String> messageIds, Instant until);

  /** Marks the message consumed, in a transaction of its own; releases the lease. */
  void markConsumed(String consumerId, String messageId, Instant at);

  /**
   * Marks the message consumed in {@code tx}, for example inside a outbox command's unit of work.
   */
  void markConsumed(LocalTransaction tx, String consumerId, String messageId, Instant at);

  /**
   * Records a failed attempt, releases the lease and makes the message due again at {@code
   * nextAttemptAt}.
   */
  void recordFailure(
      String consumerId, String messageId, DeliveryFailure failure, Instant nextAttemptAt);

  /** Sets the message aside with {@code failure} and {@code reason}; releases the lease. */
  void setAside(String consumerId, String messageId, DeliveryFailure failure, String reason);

  /**
   * Sets the message aside in {@code tx}, like {@link #setAside(String, String, DeliveryFailure,
   * String)}, so the set-aside commits or rolls back together with the work that runs in {@code
   * tx}, for example the engine's reaction to a failed outbox command ({@code
   * specs/012-outbox-command-failure-feedback}). If {@code tx} rolls back, the message stays leased
   * by {@code consumerId}.
   *
   * <p>This default throws {@link UnsupportedOperationException}, so a store written before the
   * method existed still compiles.
   */
  default void setAside(
      LocalTransaction tx,
      String consumerId,
      String messageId,
      DeliveryFailure failure,
      String reason) {
    throw new UnsupportedOperationException(
        getClass().getName() + " cannot set a message aside in a transaction");
  }

  /**
   * Sets the message aside in {@code tx}, like {@link #setAside(LocalTransaction, String, String,
   * DeliveryFailure, String)}, and also stores when ({@code failure.at()}) and the engine's {@code
   * reaction} to the failure report ({@code specs/023-message-operations}
   * contracts/message-store-spi.md). A stored {@link CommandFailureReaction#SENDER_REACTED} is
   * never replaced.
   *
   * <p>This default calls the 012 method and drops the reaction, which then reads back as {@code
   * null}: an operator cannot redeliver a saga-scoped command set aside that way.
   */
  default void setAside(
      LocalTransaction tx,
      String consumerId,
      String messageId,
      DeliveryFailure failure,
      String reason,
      CommandFailureReaction reaction) {
    setAside(tx, consumerId, messageId, failure, reason);
  }

  /** Releases every lease {@code consumerId} holds, leaving the messages unconsumed (shutdown). */
  void release(String consumerId);

  /**
   * @return the messages matching {@code query}, in position order
   */
  List<StoredMessage> query(MessageQuery query);

  /**
   * Makes a {@link MessageStatus#SET_ASIDE} message unconsumed again with no attempts, due at
   * {@code now}, keeping its last failure (FR-023).
   *
   * @return {@code false} if no such message is set aside
   */
  boolean redeliver(String messageId, Instant now);

  /**
   * One message by id with its payload, for an operator ({@code specs/023-message-operations}): a
   * payload that cannot be decoded is carried as its stored text (a {@code String}) instead.
   *
   * <p>This default throws {@link UnsupportedOperationException}.
   *
   * @param messageId the message; non-blank
   * @return the message, or empty if no message has the id
   */
  default Optional<StoredMessage> find(String messageId) {
    throw new UnsupportedOperationException(
        getClass().getName() + " does not support finding a message by id");
  }

  /**
   * An operator's redelivery ({@code specs/023-message-operations} contracts/message-store-spi.md):
   * in one transaction of its own, holding the message while it decides, makes a {@link
   * MessageStatus#SET_ASIDE} message unconsumed with no attempts, due at {@code now}, keeping its
   * last failure and sender reaction, and stores {@code action}. A saga-scoped command applies only
   * if its stored reaction is {@link CommandFailureReaction#IGNORED} or {@link
   * CommandFailureReaction#ANNOUNCED}. Of concurrent writes on one message at most one applies.
   *
   * <p>This default throws {@link UnsupportedOperationException}.
   *
   * @param messageId the message; non-blank
   * @param action the operator's action, kind {@code REDELIVERED}; non-null
   * @param now the due time
   * @return {@code Applied} with the message as written (without payload), or {@code NotApplied}
   *     naming why
   */
  default MessageOperationResult redeliver(String messageId, OperatorAction action, Instant now) {
    throw new UnsupportedOperationException(
        getClass().getName() + " does not support operator redelivery");
  }

  /**
   * An operator's discard (023): in one transaction of its own, holding the message, makes a {@link
   * MessageStatus#SET_ASIDE} message {@link MessageStatus#CANCELLED} at {@code now} and stores
   * {@code action}. A discarded message is never leased, and an append or {@link #appendIfAbsent}
   * with its id skips it until retention removes it.
   *
   * <p>This default throws {@link UnsupportedOperationException}.
   *
   * @param messageId the message; non-blank
   * @param action the operator's action, kind {@code DISCARDED}; non-null
   * @param now the cancellation time
   * @return {@code Applied} or {@code NotApplied}, as for {@link #redeliver(String, OperatorAction,
   *     Instant)}
   */
  default MessageOperationResult discard(String messageId, OperatorAction action, Instant now) {
    throw new UnsupportedOperationException(
        getClass().getName() + " does not support operator discard");
  }

  /**
   * Deletes at most {@code batchSize} {@link MessageStatus#CONSUMED} messages consumed before
   * {@code cutoff}.
   *
   * @return the number deleted
   */
  int purgeConsumed(Instant cutoff, int batchSize);

  /**
   * Whether this store keeps a message's {@link NewMessage#notBefore()} and implements {@link
   * #cancel(LocalTransaction, Collection, Instant)} ({@code specs/017-saga-deadlines} FR-001 to
   * FR-005). A message with a {@code notBefore} is held back by the leasable rule above: its {@code
   * nextAttemptAt} starts at {@code notBefore}.
   *
   * @return {@code false} unless the store overrides it
   */
  default boolean supportsScheduling() {
    return false;
  }

  /**
   * Cancels, in {@code tx}, each listed message that is {@link MessageStatus#UNCONSUMED} and not
   * held by an unexpired lease at {@code at}: it becomes {@link MessageStatus#CANCELLED} with
   * {@code consumedAt = at}, is never leased again and does not block its ordering key. A leased,
   * consumed, set-aside, cancelled or unknown message is left unchanged. If {@code tx} rolls back,
   * nothing is cancelled.
   *
   * <p>This default throws {@link UnsupportedOperationException}.
   *
   * @param tx the transaction to write in
   * @param messageIds the messages to cancel
   * @param at the cancellation time, also the time leases are judged against
   * @return the ids of the messages this call cancelled
   */
  default Set<String> cancel(LocalTransaction tx, Collection<String> messageIds, Instant at) {
    throw new UnsupportedOperationException(
        getClass().getName() + " does not support cancelling messages");
  }

  /**
   * Appends, in {@code tx}, each entry whose {@code messageId} no message in the store has, in any
   * status but {@link MessageStatus#CANCELLED}, and returns the ids it did not append ({@code
   * specs/021-sender-command-identity}). An appended entry is stored exactly as {@link #append}
   * stores it. An entry whose id belongs to a cancelled message replaces that message: a cancelled
   * message was never handled, so the entry is stored as a new append would be, with a new position
   * and no attempts, lease or failure, and the old message is gone. Of two entries with the same id
   * in one call, the first is appended and the second skipped. Atomic against concurrent calls: of
   * two transactions appending the same id, exactly one has it stored once both commit, and neither
   * throws for it. A message removed by {@link #purgeConsumed} no longer counts. {@link #append} is
   * unchanged: it still throws for a duplicate id.
   *
   * <p>This default throws {@link UnsupportedOperationException}.
   *
   * @param tx the transaction to write in
   * @param entries the messages to append, in position order
   * @return the ids of the entries that were not appended; empty if all were
   */
  default Set<String> appendIfAbsent(LocalTransaction tx, List<NewMessage> entries) {
    throw new UnsupportedOperationException(
        getClass().getName() + " does not support appending messages if absent");
  }

  /**
   * Moves the due time of {@code messageId} to {@code notBefore}, in {@code tx}, if at {@code at}
   * the message is {@link MessageStatus#UNCONSUMED}, not held by an unexpired lease, has a {@link
   * NewMessage#notBefore()} and has had no attempt ({@code specs/021-sender-command-identity}). Its
   * {@code notBefore} and {@code nextAttemptAt} both become {@code notBefore}. Otherwise nothing
   * changes. If {@code tx} rolls back, nothing changes.
   *
   * <p>This default throws {@link UnsupportedOperationException}.
   *
   * @param tx the transaction to write in
   * @param messageId the message to move
   * @param notBefore the new due time; a time in the past makes it due at once
   * @param at the current time, which leases are judged against
   * @return whether the message was moved
   */
  default boolean reschedule(LocalTransaction tx, String messageId, Instant notBefore, Instant at) {
    throw new UnsupportedOperationException(
        getClass().getName() + " does not support rescheduling messages");
  }
}
