package io.github.gkosharovdev.sagaforge.storage.postgres;

import io.github.gkosharovdev.sagaforge.core.operations.MessageOperationResult;
import io.github.gkosharovdev.sagaforge.core.operations.MessageRejection;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorAction;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorActionKind;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailureReaction;
import io.github.gkosharovdev.sagaforge.core.spi.LocalTransaction;
import io.github.gkosharovdev.sagaforge.core.spi.TransactionBoundary;
import io.github.gkosharovdev.sagaforge.core.spi.model.MessageTypes;
import io.github.gkosharovdev.sagaforge.core.spi.store.DeliveryFailure;
import io.github.gkosharovdev.sagaforge.core.spi.store.DuplicateMessageException;
import io.github.gkosharovdev.sagaforge.core.spi.store.LeaderElection;
import io.github.gkosharovdev.sagaforge.core.spi.store.LeaderLease;
import io.github.gkosharovdev.sagaforge.core.spi.store.LeadershipLostException;
import io.github.gkosharovdev.sagaforge.core.spi.store.LeaseLostException;
import io.github.gkosharovdev.sagaforge.core.spi.store.LeasedMessages;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageKind;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageQuery;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStore;
import io.github.gkosharovdev.sagaforge.core.spi.store.NewMessage;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import io.github.gkosharovdev.sagaforge.core.spi.store.UnreadableMessageException;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.sql.DataSource;

/**
 * {@link MessageStore} over the {@code saga_message_store} and {@code saga_message_store_leader}
 * tables of {@code schema.sql} ({@code specs/007-in-memory-transport}
 * contracts/postgres-message-log.md, {@code specs/013-active-standby-relay}
 * contracts/leader-election-spi.md).
 *
 * <ul>
 *   <li>Methods taking a {@link LocalTransaction} use its {@code java.sql.Connection} resource, as
 *       {@link PostgresStorageProvider} does when it joins the engine's transaction; a failure
 *       marks that transaction rollback-only.
 *   <li>Every other method runs in a short JDBC transaction of its own on a connection from the
 *       {@link DataSource}.
 *   <li>Payloads are JSON, read and written field by field with the payload class loaded from the
 *       configured class loader; a payload that cannot be read comes back in {@link
 *       LeasedMessages#unreadable()}.
 *   <li>Leasing is one statement: due, unleased heads of their ordering key, locked with {@code FOR
 *       UPDATE SKIP LOCKED} and leased in the same {@code UPDATE}, fenced: the same transaction
 *       first holds the leadership row with {@code FOR SHARE} if the caller's lease is current, so
 *       a takeover waits until the lease commits.
 * </ul>
 *
 * <p>SQL failures propagate as {@link UncheckedSqlException}. Thread-safe.
 */
public class PostgresMessageStore implements MessageStore {

  private static final String UNIQUE_VIOLATION = "23505";
  private static final String COLUMNS =
      "position, message_id, kind, payload_type, payload, command_id, ordering_key,"
          + " source_saga_type, source_saga_id, recorded_at, status, attempts, next_attempt_at, last_failure,"
          + " leased_by, leased_until, consumed_at, set_aside_reason, external_ref, trace_context, metadata,"
          + " set_aside_at, sender_reaction, operator_action, operator_name, operator_reason, operator_at";

  private final DataSource dataSource;
  private final ClassLoader payloadClassLoader;
  private final MessageTypes messageTypes;
  private final PostgresLeaderElection leaderElection;

  /**
   * @param dataSource the database holding saga state; non-null
   * @param transactions the boundary whose transactions {@link #append} joins; non-null (kept for
   *     symmetry with {@link PostgresStorageProvider}; transactions are passed explicitly)
   */
  public PostgresMessageStore(DataSource dataSource, TransactionBoundary transactions) {
    this(dataSource, transactions, Thread.currentThread().getContextClassLoader());
  }

  /**
   * @param payloadClassLoader loads payload classes when reading; non-null
   */
  public PostgresMessageStore(
      DataSource dataSource, TransactionBoundary transactions, ClassLoader payloadClassLoader) {
    this(dataSource, transactions, payloadClassLoader, MessageTypes.none());
  }

  /**
   * A store that reads payload types through {@code messageTypes} ({@code
   * specs/024-stable-message-names}): a stable name a registered type declares is read as that
   * type, any other payload type is loaded as a class name.
   *
   * @param payloadClassLoader loads payload classes by class name when reading; non-null
   * @param messageTypes the model's message types by stable name; non-null
   */
  public PostgresMessageStore(
      DataSource dataSource,
      TransactionBoundary transactions,
      ClassLoader payloadClassLoader,
      MessageTypes messageTypes) {
    if (dataSource == null
        || transactions == null
        || payloadClassLoader == null
        || messageTypes == null) {
      throw new IllegalArgumentException(
          "dataSource, transactions, payloadClassLoader and messageTypes must not be null");
    }
    this.dataSource = dataSource;
    this.payloadClassLoader = payloadClassLoader;
    this.messageTypes = messageTypes;
    this.leaderElection = new PostgresLeaderElection(dataSource);
  }

  @Override
  public LeaderElection leaderElection() {
    return leaderElection;
  }

  // ----- append
  // -------------------------------------------------------------------------------------------

  @Override
  public void append(LocalTransaction tx, List<NewMessage> entries) {
    insert(tx, entries, null, true);
  }

  /**
   * Appends {@code entry} without its payload, as Spring Modulith interop's delivery record whose
   * payload the registry holds ({@code specs/007-in-memory-transport} FR-028a).
   *
   * @param externalRef the registry's publication identity; non-blank
   */
  public void appendDeliveryRecord(LocalTransaction tx, NewMessage entry, String externalRef) {
    if (externalRef == null || externalRef.isBlank()) {
      throw new IllegalArgumentException("externalRef must not be blank");
    }
    insert(tx, List.of(entry), externalRef, false);
  }

  /**
   * Appends {@code entry} as {@link #appendDeliveryRecord} does, unless a message with its id is
   * already in the store ({@code specs/021-sender-command-identity} research R11).
   *
   * @param externalRef the registry's publication identity; non-blank
   * @return whether the record was appended
   */
  public boolean appendDeliveryRecordIfAbsent(
      LocalTransaction tx, NewMessage entry, String externalRef) {
    if (externalRef == null || externalRef.isBlank()) {
      throw new IllegalArgumentException("externalRef must not be blank");
    }
    return insertIfAbsent(tx, List.of(entry), externalRef, false, SKIP_EXISTING).isEmpty();
  }

  @Override
  public Set<String> appendIfAbsent(LocalTransaction tx, List<NewMessage> entries) {
    return insertIfAbsent(tx, entries, null, true, REVIVE_CANCELLED);
  }

  private static final String SKIP_EXISTING = " ON CONFLICT (message_id) DO NOTHING";

  /**
   * A cancelled message was never handled, so its id is stored again as a new append: a fresh
   * position, the new entry's values and no delivery state ({@code
   * specs/021-sender-command-identity} D2 as revised for booking-service SF-26). A message in any
   * other status is kept, and a racing second revival sees the first's {@code UNCONSUMED} row and
   * skips.
   */
  private static final String REVIVE_CANCELLED =
      " ON CONFLICT (message_id) DO UPDATE SET"
          + " position = nextval(pg_get_serial_sequence('saga_message_store', 'position')),"
          + " kind = EXCLUDED.kind, payload_type = EXCLUDED.payload_type, payload = EXCLUDED.payload,"
          + " command_id = EXCLUDED.command_id, ordering_key = EXCLUDED.ordering_key,"
          + " source_saga_type = EXCLUDED.source_saga_type, source_saga_id = EXCLUDED.source_saga_id,"
          + " recorded_at = EXCLUDED.recorded_at, status = 'UNCONSUMED', attempts = 0,"
          + " next_attempt_at = EXCLUDED.next_attempt_at, last_failure = NULL, leased_by = NULL,"
          + " leased_until = NULL, consumed_at = NULL, set_aside_reason = NULL,"
          + " external_ref = EXCLUDED.external_ref, trace_context = EXCLUDED.trace_context,"
          + " not_before = EXCLUDED.not_before, metadata = EXCLUDED.metadata"
          + " WHERE saga_message_store.status = 'CANCELLED'"
          + " AND saga_message_store.operator_action IS DISTINCT FROM 'DISCARDED'";

  private static final String INSERT_SQL =
      "INSERT INTO saga_message_store (message_id, kind, payload_type, payload, command_id, ordering_key,"
          + " source_saga_type, source_saga_id, recorded_at, status, attempts, next_attempt_at, external_ref,"
          + " trace_context, not_before, metadata)"
          + " VALUES (?, ?, ?, CAST(? AS JSONB), CAST(? AS JSONB), ?, ?, ?, ?, 'UNCONSUMED', 0, ?, ?,"
          + " CAST(? AS JSONB), ?, CAST(? AS JSONB))";

  private void insert(
      LocalTransaction tx, List<NewMessage> entries, String externalRef, boolean withPayload) {
    if (tx == null) {
      throw new IllegalArgumentException("tx must not be null");
    }
    if (entries.isEmpty()) {
      return;
    }
    Connection connection = connectionOf(tx);
    try (PreparedStatement statement = connection.prepareStatement(INSERT_SQL)) {
      for (NewMessage entry : entries) {
        bind(statement, entry, externalRef, withPayload);
        statement.addBatch();
      }
      statement.executeBatch();
    } catch (SQLException e) {
      tx.setRollbackOnly();
      if (isUniqueViolation(e)) {
        throw new DuplicateMessageException(duplicatedId(entries, e));
      }
      throw new UncheckedSqlException("could not append " + entries.size() + " message(s)", e);
    } catch (RuntimeException e) {
      tx.setRollbackOnly();
      throw e;
    }
  }

  /**
   * One statement per entry, not a batch: whether a row came back tells an inserted entry from a
   * skipped one, which a batch rewritten by the driver ({@code reWriteBatchedInserts}) cannot.
   */
  private Set<String> insertIfAbsent(
      LocalTransaction tx,
      List<NewMessage> entries,
      String externalRef,
      boolean withPayload,
      String onConflict) {
    if (tx == null) {
      throw new IllegalArgumentException("tx must not be null");
    }
    if (entries.isEmpty()) {
      return Set.of();
    }
    Connection connection = connectionOf(tx);
    Set<String> skipped = new java.util.LinkedHashSet<>();
    try (PreparedStatement statement =
        connection.prepareStatement(INSERT_SQL + onConflict + " RETURNING message_id")) {
      for (NewMessage entry : entries) {
        bind(statement, entry, externalRef, withPayload);
        try (ResultSet inserted = statement.executeQuery()) {
          if (!inserted.next()) {
            skipped.add(entry.messageId());
          }
        }
      }
      return Set.copyOf(skipped);
    } catch (SQLException e) {
      tx.setRollbackOnly();
      throw new UncheckedSqlException(
          "could not append " + entries.size() + " message(s) if absent", e);
    } catch (RuntimeException e) {
      tx.setRollbackOnly();
      throw e;
    }
  }

  private static void bind(
      PreparedStatement statement, NewMessage entry, String externalRef, boolean withPayload)
      throws SQLException {
    statement.setString(1, entry.messageId());
    statement.setString(2, entry.kind().name());
    statement.setString(3, entry.payloadType());
    statement.setString(4, withPayload ? PayloadCodec.encode(entry.payload()) : null);
    statement.setString(
        5, entry.commandId() == null ? null : PayloadCodec.encodeCommandId(entry.commandId()));
    statement.setString(6, entry.orderingKey());
    statement.setString(7, entry.sourceSagaType());
    statement.setString(8, entry.sourceSagaId());
    statement.setObject(9, utc(entry.recordedAt()));
    statement.setObject(10, utc(entry.isScheduled() ? entry.notBefore() : entry.recordedAt()));
    statement.setString(11, externalRef);
    statement.setString(
        12,
        entry.traceContext().isEmpty()
            ? null
            : JsonCodec.encodeObject("trace_context", entry.traceContext()));
    statement.setObject(13, entry.isScheduled() ? utc(entry.notBefore()) : null);
    statement.setString(14, JsonCodec.encodeMetadata(entry.metadata()));
  }

  private static Connection connectionOf(LocalTransaction tx) {
    return tx.resource(Connection.class)
        .orElseThrow(
            () ->
                new IllegalStateException(
                    "The active transaction has no java.sql.Connection resource; PostgresMessageStore cannot join it"));
  }

  /**
   * The external reference of a delivery record (Spring Modulith interop, FR-028a).
   *
   * @return the registry publication identity of {@code messageId}, if it has one
   */
  public java.util.Optional<String> externalRef(String messageId) {
    return inOwnTransaction(
        "read the external reference of " + messageId,
        connection -> {
          try (PreparedStatement statement =
              connection.prepareStatement(
                  "SELECT external_ref FROM saga_message_store WHERE message_id = ?")) {
            statement.setString(1, messageId);
            try (ResultSet resultSet = statement.executeQuery()) {
              return resultSet.next()
                  ? java.util.Optional.ofNullable(resultSet.getString(1))
                  : java.util.Optional.<String>empty();
            }
          }
        });
  }

  // ----- scheduling (specs/017-saga-deadlines)
  // ------------------------------------------------------------

  @Override
  public boolean supportsScheduling() {
    return true;
  }

  @Override
  public Set<String> cancel(LocalTransaction tx, Collection<String> messageIds, Instant at) {
    if (tx == null) {
      throw new IllegalArgumentException("tx must not be null");
    }
    if (messageIds.isEmpty()) {
      return Set.of();
    }
    Connection connection =
        tx.resource(Connection.class)
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "The active transaction has no java.sql.Connection resource; PostgresMessageStore cannot join it"));
    try (PreparedStatement statement =
        connection.prepareStatement(
            "UPDATE saga_message_store"
                + " SET status = 'CANCELLED', consumed_at = ?, leased_by = NULL, leased_until = NULL"
                + " WHERE message_id = ANY (?) AND status = 'UNCONSUMED'"
                + " AND (leased_until IS NULL OR leased_until <= ?) RETURNING message_id")) {
      statement.setObject(1, utc(at));
      statement.setArray(2, connection.createArrayOf("varchar", messageIds.toArray()));
      statement.setObject(3, utc(at));
      Set<String> cancelled = new HashSet<>();
      try (ResultSet resultSet = statement.executeQuery()) {
        while (resultSet.next()) {
          cancelled.add(resultSet.getString(1));
        }
      }
      return Set.copyOf(cancelled);
    } catch (SQLException e) {
      tx.setRollbackOnly();
      throw new UncheckedSqlException("could not cancel " + messageIds.size() + " message(s)", e);
    } catch (RuntimeException e) {
      tx.setRollbackOnly();
      throw e;
    }
  }

  @Override
  public boolean reschedule(LocalTransaction tx, String messageId, Instant notBefore, Instant at) {
    if (tx == null) {
      throw new IllegalArgumentException("tx must not be null");
    }
    Connection connection = connectionOf(tx);
    try (PreparedStatement statement =
        connection.prepareStatement(
            "UPDATE saga_message_store SET not_before = ?, next_attempt_at = ?"
                + " WHERE message_id = ? AND status = 'UNCONSUMED'"
                + " AND (leased_until IS NULL OR leased_until <= ?)"
                + " AND not_before IS NOT NULL AND attempts = 0")) {
      statement.setObject(1, utc(notBefore));
      statement.setObject(2, utc(notBefore));
      statement.setString(3, messageId);
      statement.setObject(4, utc(at));
      return statement.executeUpdate() == 1;
    } catch (SQLException e) {
      tx.setRollbackOnly();
      throw new UncheckedSqlException("could not reschedule message " + messageId, e);
    } catch (RuntimeException e) {
      tx.setRollbackOnly();
      throw e;
    }
  }

  // ----- leasing and leaseholder writes
  // --------------------------------------------------------------------

  @Override
  public LeasedMessages lease(LeaderLease leader, Instant now, Duration leaseDuration, int limit) {
    String sql =
        "WITH due AS (SELECT m.position FROM saga_message_store m"
            + " WHERE m.status = 'UNCONSUMED' AND m.next_attempt_at <= ?"
            + " AND (m.leased_until IS NULL OR m.leased_until <= ?)"
            + " AND NOT EXISTS (SELECT 1 FROM saga_message_store e WHERE e.ordering_key = m.ordering_key"
            + " AND e.status = 'UNCONSUMED' AND e.position < m.position)"
            + " ORDER BY m.position LIMIT ? FOR UPDATE SKIP LOCKED)"
            + " UPDATE saga_message_store m SET leased_by = ?, leased_until = ?, attempts = m.attempts + 1"
            + " FROM due WHERE m.position = due.position RETURNING "
            + qualified("m");
    List<StoredMessage> rows =
        inOwnTransaction(
            "lease messages",
            connection -> {
              if (!PostgresLeaderElection.holdIfCurrent(connection, leader, now)) {
                throw new LeadershipLostException(leader);
              }
              try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setObject(1, utc(now));
                statement.setObject(2, utc(now));
                statement.setInt(3, limit);
                statement.setString(4, leader.holderId());
                statement.setObject(5, utc(now.plus(leaseDuration)));
                return readAll(statement, true);
              }
            });
    rows = new ArrayList<>(rows);
    rows.sort(Comparator.comparingLong(StoredMessage::position));
    List<StoredMessage> readable = new ArrayList<>();
    List<UnreadableMessageException> unreadable = new ArrayList<>();
    for (StoredMessage row : rows) {
      if (row.externalRef() != null) {
        readable.add(row.withoutPayload());
        continue;
      }
      try {
        readable.add(row.withPayload(decode(row.payloadType(), (String) row.payload())));
      } catch (ClassNotFoundException | RuntimeException e) {
        unreadable.add(new UnreadableMessageException(row, e));
      }
    }
    return new LeasedMessages(readable, unreadable);
  }

  @Override
  public Set<String> renew(String consumerId, Collection<String> messageIds, Instant until) {
    if (messageIds.isEmpty()) {
      return Set.of();
    }
    Set<String> renewed =
        inOwnTransaction(
            "renew leases",
            connection -> {
              try (PreparedStatement statement =
                  connection.prepareStatement(
                      "UPDATE saga_message_store"
                          + " SET leased_until = ? WHERE leased_by = ? AND status = 'UNCONSUMED'"
                          + " AND message_id = ANY (?) RETURNING message_id")) {
                Array ids = connection.createArrayOf("varchar", messageIds.toArray());
                statement.setObject(1, utc(until));
                statement.setString(2, consumerId);
                statement.setArray(3, ids);
                Set<String> found = new HashSet<>();
                try (ResultSet resultSet = statement.executeQuery()) {
                  while (resultSet.next()) {
                    found.add(resultSet.getString(1));
                  }
                }
                return found;
              }
            });
    Set<String> lost = new HashSet<>(messageIds);
    lost.removeAll(renewed);
    return lost;
  }

  @Override
  public void markConsumed(String consumerId, String messageId, Instant at) {
    inOwnTransaction(
        "mark message " + messageId + " consumed",
        connection -> {
          consume(connection, consumerId, messageId, at);
          return null;
        });
  }

  @Override
  public void markConsumed(LocalTransaction tx, String consumerId, String messageId, Instant at) {
    Connection connection =
        tx.resource(Connection.class)
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "The active transaction has no java.sql.Connection resource; PostgresMessageStore cannot join it"));
    try {
      consume(connection, consumerId, messageId, at);
    } catch (SQLException e) {
      tx.setRollbackOnly();
      throw new UncheckedSqlException("could not mark message " + messageId + " consumed", e);
    } catch (RuntimeException e) {
      tx.setRollbackOnly();
      throw e;
    }
  }

  private static void consume(
      Connection connection, String consumerId, String messageId, Instant at) throws SQLException {
    holderUpdate(
        connection,
        consumerId,
        messageId,
        "status = 'CONSUMED', consumed_at = ?, leased_by = NULL," + " leased_until = NULL",
        statement -> statement.setObject(1, utc(at)));
  }

  @Override
  public void recordFailure(
      String consumerId, String messageId, DeliveryFailure failure, Instant nextAttemptAt) {
    inOwnTransaction(
        "record a failure of message " + messageId,
        connection -> {
          holderUpdate(
              connection,
              consumerId,
              messageId,
              "last_failure = CAST(? AS JSONB), next_attempt_at = ?,"
                  + " leased_by = NULL, leased_until = NULL",
              statement -> {
                statement.setString(1, PayloadCodec.encodeFailure(failure));
                statement.setObject(2, utc(nextAttemptAt));
              });
          return null;
        });
  }

  @Override
  public void setAside(
      String consumerId, String messageId, DeliveryFailure failure, String reason) {
    inOwnTransaction(
        "set message " + messageId + " aside",
        connection -> {
          putAside(connection, consumerId, messageId, failure, reason);
          return null;
        });
  }

  /**
   * Sets the message aside in the caller's transaction ({@code
   * specs/012-outbox-command-failure-feedback}).
   */
  @Override
  public void setAside(
      LocalTransaction tx,
      String consumerId,
      String messageId,
      DeliveryFailure failure,
      String reason) {
    Connection connection =
        tx.resource(Connection.class)
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "The active transaction has no java.sql.Connection resource; PostgresMessageStore cannot join it"));
    try {
      putAside(connection, consumerId, messageId, failure, reason);
    } catch (SQLException e) {
      tx.setRollbackOnly();
      throw new UncheckedSqlException("could not set message " + messageId + " aside", e);
    } catch (RuntimeException e) {
      tx.setRollbackOnly();
      throw e;
    }
  }

  /**
   * Sets the message aside in the caller's transaction and stores the engine's reaction ({@code
   * specs/023-message-operations}); a stored {@code SENDER_REACTED} is kept.
   */
  @Override
  public void setAside(
      LocalTransaction tx,
      String consumerId,
      String messageId,
      DeliveryFailure failure,
      String reason,
      CommandFailureReaction reaction) {
    Connection connection =
        tx.resource(Connection.class)
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "The active transaction has no java.sql.Connection resource; PostgresMessageStore cannot join it"));
    try {
      putAside(connection, consumerId, messageId, failure, reason, reaction);
    } catch (SQLException e) {
      tx.setRollbackOnly();
      throw new UncheckedSqlException("could not set message " + messageId + " aside", e);
    } catch (RuntimeException e) {
      tx.setRollbackOnly();
      throw e;
    }
  }

  private static void putAside(
      Connection connection,
      String consumerId,
      String messageId,
      DeliveryFailure failure,
      String reason)
      throws SQLException {
    putAside(connection, consumerId, messageId, failure, reason, null);
  }

  private static void putAside(
      Connection connection,
      String consumerId,
      String messageId,
      DeliveryFailure failure,
      String reason,
      CommandFailureReaction reaction)
      throws SQLException {
    String trimmed = reason.length() > 4096 ? reason.substring(0, 4096) : reason;
    holderUpdate(
        connection,
        consumerId,
        messageId,
        "status = 'SET_ASIDE', set_aside_reason = ?,"
            + " last_failure = CAST(? AS JSONB), leased_by = NULL, leased_until = NULL,"
            + " set_aside_at = ?, sender_reaction = CASE WHEN sender_reaction = 'SENDER_REACTED'"
            + " THEN sender_reaction ELSE coalesce(?, sender_reaction) END",
        statement -> {
          statement.setString(1, trimmed);
          statement.setString(2, PayloadCodec.encodeFailure(failure));
          statement.setObject(3, utc(failure.at()));
          statement.setString(4, reaction == null ? null : reaction.name());
        });
  }

  @Override
  public void release(String consumerId) {
    inOwnTransaction(
        "release the leases of " + consumerId,
        connection -> {
          try (PreparedStatement statement =
              connection.prepareStatement(
                  "UPDATE saga_message_store"
                      + " SET leased_by = NULL, leased_until = NULL WHERE leased_by = ?")) {
            statement.setString(1, consumerId);
            statement.executeUpdate();
          }
          return null;
        });
  }

  // ----- operator
  // -----------------------------------------------------------------------------------------

  @Override
  public List<StoredMessage> query(MessageQuery query) {
    StringBuilder sql =
        new StringBuilder("SELECT ").append(COLUMNS).append(" FROM saga_message_store WHERE TRUE");
    List<Object> params = new ArrayList<>();
    if (!query.statuses().isEmpty()) {
      sql.append(" AND status IN (")
          .append(query.statuses().stream().map(s -> "?").collect(Collectors.joining(", ")))
          .append(")");
      query.statuses().stream().map(Enum::name).sorted().forEach(params::add);
    }
    if (query.sourceSagaId() != null) {
      sql.append(" AND source_saga_type = ? AND source_saga_id = ?");
      params.add(query.sourceSagaType());
      params.add(query.sourceSagaId());
    }
    if (query.orderingKey() != null) {
      sql.append(" AND ordering_key = ?");
      params.add(query.orderingKey());
    }
    if (query.payloadType() != null) {
      sql.append(" AND payload_type = ?");
      params.add(query.payloadType());
    }
    if (query.kind() != null) {
      sql.append(" AND kind = ?");
      params.add(query.kind().name());
    }
    if (query.afterPosition() > 0) {
      sql.append(" AND position > ?");
      params.add(query.afterPosition());
    }
    sql.append(" ORDER BY position LIMIT ?");
    params.add(query.limit());
    List<StoredMessage> rows =
        inOwnTransaction(
            "query messages",
            connection -> {
              try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
                for (int i = 0; i < params.size(); i++) {
                  statement.setObject(i + 1, params.get(i));
                }
                return readAll(statement, query.includePayload());
              }
            });
    if (!query.includePayload()) {
      return rows;
    }
    List<StoredMessage> decoded = new ArrayList<>();
    for (StoredMessage row : rows) {
      if (!row.hasPayload()) {
        continue;
      }
      try {
        decoded.add(row.withPayload(decode(row.payloadType(), (String) row.payload())));
      } catch (ClassNotFoundException | RuntimeException unreadable) {
        // Left out: a diagnostic query never fails on an unreadable payload.
      }
    }
    return decoded;
  }

  @Override
  public boolean redeliver(String messageId, Instant now) {
    return inOwnTransaction(
        "redeliver message " + messageId,
        connection -> {
          try (PreparedStatement statement =
              connection.prepareStatement(
                  "UPDATE saga_message_store"
                      + " SET status = 'UNCONSUMED', attempts = 0, next_attempt_at = ?, set_aside_reason = NULL,"
                      + " set_aside_at = NULL WHERE message_id = ? AND status = 'SET_ASIDE'")) {
            statement.setObject(1, utc(now));
            statement.setString(2, messageId);
            return statement.executeUpdate() == 1;
          }
        });
  }

  @Override
  public Optional<StoredMessage> find(String messageId) {
    Optional<StoredMessage> row =
        inOwnTransaction(
            "find message " + messageId, connection -> selectRow(connection, messageId, false));
    return row.map(
        message -> {
          if (!message.hasPayload()) {
            return message;
          }
          try {
            return message.withPayload(decode(message.payloadType(), (String) message.payload()));
          } catch (ClassNotFoundException | RuntimeException unreadable) {
            return message; // the stored text, for an operator to read
          }
        });
  }

  @Override
  public MessageOperationResult redeliver(String messageId, OperatorAction action, Instant now) {
    return operatorWrite(
        "redeliver message " + messageId,
        messageId,
        StoredMessage::redeliveryRefusal,
        "status = 'UNCONSUMED', attempts = 0, next_attempt_at = ?, set_aside_reason = NULL,"
            + " set_aside_at = NULL, leased_by = NULL, leased_until = NULL",
        action,
        now);
  }

  @Override
  public MessageOperationResult discard(String messageId, OperatorAction action, Instant now) {
    return operatorWrite(
        "discard message " + messageId,
        messageId,
        StoredMessage::discardRefusal,
        "status = 'CANCELLED', consumed_at = ?, set_aside_reason = NULL, set_aside_at = NULL,"
            + " leased_by = NULL, leased_until = NULL",
        action,
        now);
  }

  /**
   * One operator write (contracts/message-store-spi.md): holds the row, asks it whether the action
   * applies, and if so updates it with {@code assignments} (whose one parameter is {@code now}) and
   * the operator action, all in one transaction.
   */
  private MessageOperationResult operatorWrite(
      String description,
      String messageId,
      Function<StoredMessage, Optional<MessageOperationResult.NotApplied>> refusal,
      String assignments,
      OperatorAction action,
      Instant now) {
    if (messageId == null || messageId.isBlank()) {
      throw new IllegalArgumentException("messageId must not be blank");
    }
    if (action == null || now == null) {
      throw new IllegalArgumentException("action and now must not be null");
    }
    return inOwnTransaction(
        description,
        connection -> {
          Optional<StoredMessage> held = selectRow(connection, messageId, true);
          if (held.isEmpty()) {
            return MessageOperationResult.NotApplied.of(MessageRejection.NOT_FOUND);
          }
          Optional<MessageOperationResult.NotApplied> refused = refusal.apply(held.get());
          if (refused.isPresent()) {
            return refused.get();
          }
          try (PreparedStatement statement =
              connection.prepareStatement(
                  "UPDATE saga_message_store SET "
                      + assignments
                      + ", operator_action = ?, operator_name = ?, operator_reason = ?,"
                      + " operator_at = ? WHERE message_id = ? RETURNING "
                      + COLUMNS)) {
            statement.setObject(1, utc(now));
            statement.setString(2, action.kind().name());
            statement.setString(3, action.operator());
            statement.setString(4, action.reason());
            statement.setObject(5, utc(action.at()));
            statement.setString(6, messageId);
            return new MessageOperationResult.Applied(readAll(statement, false).get(0));
          }
        });
  }

  /** The row with {@code messageId}, its payload as stored text; locked with {@code lock}. */
  private static Optional<StoredMessage> selectRow(
      Connection connection, String messageId, boolean lock) throws SQLException {
    try (PreparedStatement statement =
        connection.prepareStatement(
            "SELECT "
                + COLUMNS
                + " FROM saga_message_store WHERE message_id = ?"
                + (lock ? " FOR UPDATE" : ""))) {
      statement.setString(1, messageId);
      List<StoredMessage> rows = readAll(statement, !lock);
      return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }
  }

  @Override
  public int purgeConsumed(Instant cutoff, int batchSize) {
    return inOwnTransaction(
        "purge consumed messages",
        connection -> {
          try (PreparedStatement statement =
              connection.prepareStatement(
                  "DELETE FROM saga_message_store"
                      + " WHERE position IN (SELECT position FROM saga_message_store"
                      + " WHERE status IN ('CONSUMED', 'CANCELLED') AND consumed_at < ? ORDER BY position LIMIT ?)")) {
            statement.setObject(1, utc(cutoff));
            statement.setInt(2, batchSize);
            return statement.executeUpdate();
          }
        });
  }

  // ----- helpers
  // ------------------------------------------------------------------------------------------

  private Object decode(String payloadType, String json) throws ClassNotFoundException {
    if (json == null) {
      throw new IllegalStateException("message has no payload");
    }
    return PayloadCodec.decode(messageTypes.resolve(payloadType, payloadClassLoader), json);
  }

  /**
   * Reads rows; with {@code rawPayload} the payload JSON text is carried as the payload, otherwise
   * none.
   */
  private static List<StoredMessage> readAll(PreparedStatement statement, boolean rawPayload)
      throws SQLException {
    List<StoredMessage> rows = new ArrayList<>();
    try (ResultSet resultSet = statement.executeQuery()) {
      while (resultSet.next()) {
        rows.add(row(resultSet, rawPayload));
      }
    }
    return rows;
  }

  private static StoredMessage row(ResultSet r, boolean rawPayload) throws SQLException {
    String commandId = r.getString("command_id");
    String lastFailure = r.getString("last_failure");
    return new StoredMessage(
            r.getLong("position"),
            r.getString("message_id"),
            MessageKind.valueOf(r.getString("kind")),
            r.getString("payload_type"),
            rawPayload ? r.getString("payload") : null,
            commandId == null ? null : PayloadCodec.decodeCommandId(commandId),
            r.getString("ordering_key"),
            r.getString("source_saga_type"),
            r.getString("source_saga_id"),
            instant(r, "recorded_at"),
            MessageStatus.valueOf(r.getString("status")),
            r.getInt("attempts"),
            instant(r, "next_attempt_at"),
            lastFailure == null ? null : PayloadCodec.decodeFailure(lastFailure),
            r.getString("leased_by"),
            instant(r, "leased_until"),
            instant(r, "consumed_at"),
            r.getString("set_aside_reason"),
            r.getString("external_ref"),
            traceContext(r.getString("trace_context")),
            JsonCodec.decodeMetadata(r.getString("metadata")))
        .withOperatorState(
            instant(r, "set_aside_at"),
            reaction(r.getString("sender_reaction")),
            operatorAction(r));
  }

  private static CommandFailureReaction reaction(String name) {
    return name == null ? null : CommandFailureReaction.valueOf(name);
  }

  private static OperatorAction operatorAction(ResultSet r) throws SQLException {
    String kind = r.getString("operator_action");
    if (kind == null) {
      return null;
    }
    return new OperatorAction(
        OperatorActionKind.valueOf(kind),
        r.getString("operator_name"),
        r.getString("operator_reason"),
        instant(r, "operator_at"));
  }

  /**
   * The stored trace context; {@code NULL} (no context, or a message stored before 010) reads as
   * empty.
   */
  private static Map<String, String> traceContext(String json) {
    if (json == null) {
      return Map.of();
    }
    Map<String, String> context = new LinkedHashMap<>();
    JsonCodec.decodeObject("trace_context", json)
        .forEach((key, value) -> context.put(key, String.valueOf(value)));
    return context;
  }

  private static String qualified(String alias) {
    return List.of(COLUMNS.split(",\\s*")).stream()
        .map(c -> alias + "." + c.strip())
        .collect(Collectors.joining(", "));
  }

  @FunctionalInterface
  private interface ParameterSetter {
    void set(PreparedStatement statement) throws SQLException;
  }

  /**
   * {@code UPDATE ... SET <assignments> WHERE message_id = ? AND leased_by = ? AND status =
   * 'UNCONSUMED'}.
   */
  private static void holderUpdate(
      Connection connection,
      String consumerId,
      String messageId,
      String assignments,
      ParameterSetter setter)
      throws SQLException {
    int assignmentParameters = (int) assignments.chars().filter(c -> c == '?').count();
    try (PreparedStatement statement =
        connection.prepareStatement(
            "UPDATE saga_message_store SET "
                + assignments
                + " WHERE message_id = ? AND leased_by = ? AND status = 'UNCONSUMED'")) {
      setter.set(statement);
      statement.setString(assignmentParameters + 1, messageId);
      statement.setString(assignmentParameters + 2, consumerId);
      if (statement.executeUpdate() != 1) {
        throw new LeaseLostException(messageId, consumerId);
      }
    }
  }

  private <T> T inOwnTransaction(String action, OwnTransaction.SqlWork<T> work) {
    return OwnTransaction.run(dataSource, action, work);
  }

  private static boolean isUniqueViolation(SQLException e) {
    for (SQLException current = e; current != null; current = current.getNextException()) {
      if (UNIQUE_VIOLATION.equals(current.getSQLState())) {
        return true;
      }
    }
    return false;
  }

  private static String duplicatedId(List<NewMessage> entries, SQLException e) {
    String text =
        e.getMessage() + (e.getNextException() == null ? "" : e.getNextException().getMessage());
    return entries.stream()
        .map(NewMessage::messageId)
        .filter(text::contains)
        .findFirst()
        .orElse(entries.get(0).messageId());
  }

  private static OffsetDateTime utc(Instant instant) {
    return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  private static Instant instant(ResultSet r, String column) throws SQLException {
    OffsetDateTime value = r.getObject(column, OffsetDateTime.class);
    return value == null ? null : value.toInstant();
  }

  private static Instant instant(ResultSet r, int column) throws SQLException {
    OffsetDateTime value = r.getObject(column, OffsetDateTime.class);
    return value == null ? null : value.toInstant();
  }
}
