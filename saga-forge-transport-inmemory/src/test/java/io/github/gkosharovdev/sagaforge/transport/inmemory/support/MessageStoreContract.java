package io.github.gkosharovdev.sagaforge.transport.inmemory.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import io.github.gkosharovdev.sagaforge.core.metadata.SagaMetadata;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperationResult;
import io.github.gkosharovdev.sagaforge.core.operations.MessageRejection;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorAction;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorActionKind;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailureReaction;
import io.github.gkosharovdev.sagaforge.core.spi.LocalTransaction;
import io.github.gkosharovdev.sagaforge.core.spi.TransactionBoundary;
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
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The {@link MessageStore} contract ({@code specs/007-in-memory-transport} contracts/core-spi.md,
 * data-model.md), run against every implementation: {@code InMemoryMessageStoreTest} here and the
 * Postgres container suite.
 *
 * <p>Payloads are {@link Paid} records, which every implementation must round-trip. Subclasses
 * supply a fresh log per test, the boundary its transactions join, and a way to make a message
 * unreadable.
 */
public abstract class MessageStoreContract {

  /** A payload every implementation can encode. */
  public record Paid(String orderId, long amount) {}

  protected static final Instant T0 = Instant.parse("2026-11-11T10:00:00Z");
  protected static final Duration LEASE = Duration.ofMinutes(5);

  /** How long a leadership taken by {@link #lease(String, Instant, int)} lasts. */
  protected static final Duration LEADERSHIP = Duration.ofSeconds(30);

  /**
   * @return the store under test, empty
   */
  protected abstract MessageStore log();

  /**
   * @return the boundary whose transactions {@link #log()} joins
   */
  protected abstract TransactionBoundary transactions();

  /** Makes the payload of an appended message undecodable. */
  protected abstract void makeUnreadable(String messageId);

  protected void appendCommitted(NewMessage... entries) {
    inTransaction(tx -> log().append(tx, List.of(entries)));
  }

  protected void inTransaction(Consumer<LocalTransaction> work) {
    LocalTransaction tx = transactions().begin();
    try {
      work.accept(tx);
      tx.commit();
    } catch (RuntimeException e) {
      tx.rollback();
      throw e;
    }
  }

  protected static NewMessage event(String id, String key) {
    return new NewMessage(
        id,
        MessageKind.EVENT,
        Paid.class.getName(),
        new Paid("o-" + id, 10),
        null,
        key,
        "Saga",
        "s-1",
        T0);
  }

  protected static NewMessage command(String sagaId) {
    CommandId commandId = CommandId.of(sagaId, "step", Paid.class.getName(), 1);
    return new NewMessage(
        commandId.value(),
        MessageKind.COMMAND,
        Paid.class.getName(),
        new Paid("o-c", 5),
        commandId,
        "saga:" + sagaId,
        null,
        null,
        T0);
  }

  /**
   * Leases as {@code consumer}: takes the store's leadership for it first (013), releasing another
   * consumer's, so the 007 and 017 cases below keep naming consumers as before.
   */
  protected LeasedMessages lease(String consumer, Instant now, int limit) {
    return log().lease(leaderFor(consumer, now), now, LEASE, limit);
  }

  private LeaderLease leaderFor(String consumer, Instant now) {
    LeaderElection election = log().leaderElection();
    Optional<LeaderLease> current = election.current();
    if (current.isPresent() && current.get().isHeldBy(consumer)) {
      Optional<LeaderLease> renewed = election.renew(current.get(), now, Duration.ofDays(1));
      if (renewed.isPresent()) {
        return renewed.get();
      }
    }
    current.ifPresent(lease -> election.release(lease, now));
    return election
        .tryAcquire(consumer, "host", now, Duration.ofDays(1))
        .orElseThrow(() -> new AssertionError("could not take the leadership for " + consumer));
  }

  private List<String> leaseIds(String consumer, Instant now) {
    return lease(consumer, now, 100).readable().stream().map(StoredMessage::messageId).toList();
  }

  @Test
  @DisplayName("appended entries are leasable after commit only, and vanish on rollback")
  void appendVisibility() {
    LocalTransaction tx = transactions().begin();
    log().append(tx, List.of(event("a", "k1")));
    tx.rollback();
    assertThat(leaseIds("c", T0)).isEmpty();

    appendCommitted(event("b", "k1"));
    assertThat(leaseIds("c", T0)).containsExactly("b");
  }

  @Test
  @DisplayName("a lease returns payloads intact, leases the entry and counts an attempt")
  void leaseRoundTrip() {
    appendCommitted(event("a", "k1"), command("s-9"));

    LeasedMessages leased = lease("c", T0, 10);

    assertThat(leased.readable()).hasSize(2);
    StoredMessage first = leased.readable().get(0);
    assertThat(first.payload()).isEqualTo(new Paid("o-a", 10));
    assertThat(first.attempts()).isEqualTo(1);
    assertThat(first.leasedBy()).isEqualTo("c");
    assertThat(first.leasedUntil()).isEqualTo(T0.plus(LEASE));
    StoredMessage second = leased.readable().get(1);
    assertThat(second.kind()).isEqualTo(MessageKind.COMMAND);
    assertThat(second.commandId()).isEqualTo(CommandId.of("s-9", "step", Paid.class.getName(), 1));
    assertThat(first.position()).isLessThan(second.position());
  }

  @Test
  @DisplayName(
      "only the head of an ordering key is leasable; entries without a key are independent")
  void headOfKey() {
    appendCommitted(
        event("a", "k1"), event("b", "k1"), event("c", "k2"), event("d", null), event("e", null));

    assertThat(leaseIds("c", T0)).containsExactly("a", "c", "d", "e");
    log().markConsumed("c", "a", T0);
    assertThat(leaseIds("c", T0)).containsExactly("b");
  }

  @Test
  @DisplayName("a leased entry is not leased again until its lease expires")
  void leaseExpiry() {
    appendCommitted(event("a", "k1"));
    assertThat(leaseIds("c1", T0)).containsExactly("a");

    assertThat(leaseIds("c2", T0.plusSeconds(60))).isEmpty();
    List<StoredMessage> again = lease("c2", T0.plus(LEASE).plusSeconds(1), 10).readable();
    assertThat(again)
        .singleElement()
        .satisfies(
            m -> {
              assertThat(m.leasedBy()).isEqualTo("c2");
              assertThat(m.attempts()).isEqualTo(2);
            });
  }

  @Test
  @DisplayName("writes by a consumer that lost the lease are rejected and change nothing")
  void leaseLost() {
    appendCommitted(event("a", "k1"));
    leaseIds("c1", T0);
    leaseIds("c2", T0.plus(LEASE).plusSeconds(1));

    assertThatThrownBy(() -> log().markConsumed("c1", "a", T0))
        .isInstanceOf(LeaseLostException.class);
    assertThatThrownBy(
            () ->
                log().recordFailure("c1", "a", DeliveryFailure.of(new RuntimeException(), T0), T0))
        .isInstanceOf(LeaseLostException.class);
    assertThatThrownBy(
            () -> log().setAside("c1", "a", DeliveryFailure.of(new RuntimeException(), T0), "x"))
        .isInstanceOf(LeaseLostException.class);
    assertThat(log().query(MessageQuery.builder().build()))
        .singleElement()
        .satisfies(m -> assertThat(m.status()).isEqualTo(MessageStatus.UNCONSUMED));
  }

  @Test
  @DisplayName("renew extends held leases and reports lost ones")
  void renew() {
    appendCommitted(event("a", "k1"), event("b", "k2"));
    leaseIds("c1", T0);
    log().markConsumed("c1", "b", T0);

    assertThat(log().renew("c1", List.of("a", "b"), T0.plus(LEASE).plus(LEASE)))
        .containsExactly("b");
    assertThat(leaseIds("c2", T0.plus(LEASE).plusSeconds(1))).isEmpty();
  }

  @Test
  @DisplayName(
      "a recorded failure releases the lease and delays the entry; it keeps blocking its key")
  void recordFailure() {
    appendCommitted(event("a", "k1"), event("b", "k1"));
    leaseIds("c", T0);
    log()
        .recordFailure(
            "c",
            "a",
            DeliveryFailure.of(new IllegalStateException("boom"), T0),
            T0.plusSeconds(10));

    assertThat(leaseIds("c", T0.plusSeconds(5))).isEmpty();
    List<StoredMessage> due = lease("c", T0.plusSeconds(10), 10).readable();
    assertThat(due)
        .singleElement()
        .satisfies(
            m -> {
              assertThat(m.messageId()).isEqualTo("a");
              assertThat(m.attempts()).isEqualTo(2);
              assertThat(m.lastFailure().exceptionType())
                  .isEqualTo(IllegalStateException.class.getName());
              assertThat(m.lastFailure().message()).isEqualTo("boom");
            });
  }

  @Test
  @DisplayName("a set-aside entry stops blocking its key and can be redelivered")
  void setAsideAndRedeliver() {
    appendCommitted(event("a", "k1"), event("b", "k1"));
    leaseIds("c", T0);
    log()
        .setAside(
            "c", "a", DeliveryFailure.of(new IllegalStateException("bad"), T0), "MAX_ATTEMPTS");

    assertThat(leaseIds("c", T0)).containsExactly("b");
    log().markConsumed("c", "b", T0);
    assertThat(log().redeliver("a", T0.plusSeconds(1))).isTrue();
    assertThat(log().redeliver("b", T0.plusSeconds(1))).isFalse();
    List<StoredMessage> again = lease("c", T0.plusSeconds(1), 10).readable();
    assertThat(again)
        .singleElement()
        .satisfies(
            m -> {
              assertThat(m.messageId()).isEqualTo("a");
              assertThat(m.attempts()).isEqualTo(1);
              assertThat(m.lastFailure().message()).isEqualTo("bad");
            });
  }

  @Test
  @DisplayName(
      "setAside in a transaction applies only if it commits, and keeps the lease until then (012)")
  void setAsideInTransaction() {
    appendCommitted(event("a", "k1"), event("b", "k1"));
    leaseIds("c", T0);
    DeliveryFailure failure = new DeliveryFailure("com.example.Declined", null, T0);

    LocalTransaction rolledBack = transactions().begin();
    log().setAside(rolledBack, "c", "a", failure, "FINAL_FAILURE");
    rolledBack.rollback();
    assertThat(statusOf("a")).isEqualTo(MessageStatus.UNCONSUMED);
    assertThat(leaseIds("other", T0)).isEmpty();

    inTransaction(tx -> log().setAside(tx, "c", "a", failure, "FINAL_FAILURE"));
    assertThat(statusOf("a")).isEqualTo(MessageStatus.SET_ASIDE);
    assertThat(log().query(MessageQuery.builder().statuses(MessageStatus.SET_ASIDE).build()))
        .singleElement()
        .satisfies(
            m -> {
              assertThat(m.setAsideReason()).isEqualTo("FINAL_FAILURE");
              assertThat(m.lastFailure()).isEqualTo(failure);
            });
    assertThat(leaseIds("c", T0)).containsExactly("b");
  }

  @Test
  @DisplayName("setAside in a transaction needs the lease")
  void setAsideInTransactionNeedsTheLease() {
    appendCommitted(event("a", "k1"));
    DeliveryFailure failure = new DeliveryFailure("com.example.Declined", null, T0);

    assertThatThrownBy(
            () -> inTransaction(tx -> log().setAside(tx, "c", "a", failure, "FINAL_FAILURE")))
        .isInstanceOf(LeaseLostException.class);
  }

  @Test
  @DisplayName("markConsumed in a transaction applies only if it commits")
  void markConsumedInTransaction() {
    appendCommitted(event("a", "k1"));
    leaseIds("c", T0);

    LocalTransaction rolledBack = transactions().begin();
    log().markConsumed(rolledBack, "c", "a", T0);
    rolledBack.rollback();
    assertThat(statusOf("a")).isEqualTo(MessageStatus.UNCONSUMED);

    inTransaction(tx -> log().markConsumed(tx, "c", "a", T0));
    assertThat(statusOf("a")).isEqualTo(MessageStatus.CONSUMED);
  }

  @Test
  @DisplayName("release frees every lease of a consumer")
  void release() {
    appendCommitted(event("a", "k1"), event("b", "k2"));
    leaseIds("c1", T0);
    log().release("c1");

    assertThat(leaseIds("c2", T0.plusSeconds(1))).containsExactly("a", "b");
  }

  @Test
  @DisplayName("an unreadable payload is still leased, reported apart, and can be set aside")
  void unreadable() {
    appendCommitted(event("a", "k1"), event("b", "k2"));
    makeUnreadable("a");

    LeasedMessages leased = lease("c", T0, 10);

    assertThat(leased.readable()).extracting(StoredMessage::messageId).containsExactly("b");
    assertThat(leased.unreadable())
        .singleElement()
        .satisfies(e -> assertThat(e.leased().messageId()).isEqualTo("a"));
    log().setAside("c", "a", DeliveryFailure.of(leased.unreadable().get(0), T0), "UNREADABLE");
    assertThat(statusOf("a")).isEqualTo(MessageStatus.SET_ASIDE);
  }

  @Test
  @DisplayName("a duplicate message id is rejected")
  void duplicate() {
    appendCommitted(event("a", "k1"));

    assertThatThrownBy(() -> appendCommitted(event("a", "k2")))
        .isInstanceOf(DuplicateMessageException.class);
  }

  @Test
  @DisplayName(
      "019: metadata round-trips through append, lease, failure, set-aside and queries; none"
          + " stays empty")
  void metadata() {
    SagaMetadata metadata = SagaMetadata.of(Map.of("correlationId", "c-1", "tenant", "t-9"));
    appendCommitted(event("m", "k1").withMetadata(metadata), event("n", "k2"));

    LeasedMessages leased = lease("c", T0, 10);

    assertThat(leased.readable())
        .extracting(StoredMessage::metadata)
        .containsExactly(metadata, SagaMetadata.empty());
    log()
        .recordFailure(
            "c", "m", DeliveryFailure.of(new IllegalStateException("boom"), T0), T0.plusSeconds(1));
    assertThat(log().query(MessageQuery.builder().build()))
        .extracting(StoredMessage::metadata)
        .containsExactly(metadata, SagaMetadata.empty());
  }

  @Test
  @DisplayName(
      "010: the trace context round-trips through append, lease and queries; none stays empty")
  void traceContext() {
    Map<String, String> context =
        Map.of(
            "traceparent",
            "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01",
            "tracestate",
            "vendor=value");
    NewMessage traced = event("t", "k1");
    appendCommitted(
        new NewMessage(
            traced.messageId(),
            traced.kind(),
            traced.payloadType(),
            traced.payload(),
            traced.commandId(),
            traced.orderingKey(),
            traced.sourceSagaType(),
            traced.sourceSagaId(),
            traced.recordedAt(),
            context),
        event("u", "k2"));

    LeasedMessages leased = lease("c", T0, 10);

    assertThat(leased.readable())
        .extracting(StoredMessage::traceContext)
        .containsExactly(context, Map.of());
    assertThat(log().query(MessageQuery.builder().build()))
        .extracting(StoredMessage::traceContext)
        .containsExactly(context, Map.of());
  }

  @Test
  @DisplayName(
      "queries filter by status and source saga, in position order, without payload by default")
  void query() {
    appendCommitted(event("a", "k1"), event("b", "k2"), command("s-9"));
    leaseIds("c", T0);
    log().markConsumed("c", "a", T0);

    assertThat(log().query(MessageQuery.builder().statuses(MessageStatus.UNCONSUMED).build()))
        .extracting(StoredMessage::messageId)
        .hasSize(2)
        .doesNotContain("a");
    assertThat(log().query(MessageQuery.builder().sourceSaga("Saga", "s-1").build()))
        .extracting(StoredMessage::messageId)
        .containsExactly("a", "b");
    assertThat(log().query(MessageQuery.builder().build()))
        .allSatisfy(m -> assertThat(m.hasPayload()).isFalse());
    assertThat(log().query(MessageQuery.builder().includePayload(true).limit(1).build()))
        .singleElement()
        .satisfies(m -> assertThat(m.payload()).isEqualTo(new Paid("o-a", 10)));
  }

  @Test
  @DisplayName("purge removes consumed entries older than the cutoff, in batches, and nothing else")
  void purge() {
    appendCommitted(event("a", "k1"), event("b", "k2"), event("c", "k3"), event("d", "k4"));
    leaseIds("c", T0);
    log().markConsumed("c", "a", T0);
    log().markConsumed("c", "b", T0);
    log().markConsumed("c", "c", T0.plusSeconds(100));
    log().setAside("c", "d", DeliveryFailure.of(new RuntimeException(), T0), "MAX_ATTEMPTS");

    assertThat(log().purgeConsumed(T0.plusSeconds(50), 1)).isEqualTo(1);
    assertThat(log().purgeConsumed(T0.plusSeconds(50), 10)).isEqualTo(1);
    assertThat(log().purgeConsumed(T0.plusSeconds(50), 10)).isZero();
    assertThat(log().query(MessageQuery.builder().build()))
        .extracting(StoredMessage::messageId)
        .containsExactly("c", "d");
  }

  private MessageStatus statusOf(String id) {
    return log().query(MessageQuery.builder().build()).stream()
        .filter(m -> m.messageId().equals(id))
        .findFirst()
        .orElseThrow()
        .status();
  }

  // ---- specs/017-saga-deadlines: scheduling (contracts/message-store-scheduling.md) ----

  protected static NewMessage scheduled(String id, Instant notBefore) {
    return new NewMessage(
        id,
        MessageKind.EVENT,
        Paid.class.getName(),
        new Paid("o-" + id, 1),
        null,
        null,
        "Saga",
        "s-1",
        T0,
        Map.of(),
        notBefore);
  }

  protected static NewMessage scheduledCommand(String sagaId, Instant notBefore) {
    CommandId commandId = CommandId.of(sagaId, "step", Paid.class.getName(), 7);
    return new NewMessage(
        commandId.value(),
        MessageKind.COMMAND,
        Paid.class.getName(),
        new Paid("o-sc", 2),
        commandId,
        null,
        "Saga",
        sagaId,
        T0,
        Map.of(),
        notBefore);
  }

  private java.util.Set<String> cancelCommitted(Instant at, String... ids) {
    java.util.concurrent.atomic.AtomicReference<java.util.Set<String>> result =
        new java.util.concurrent.atomic.AtomicReference<>();
    inTransaction(tx -> result.set(log().cancel(tx, List.of(ids), at)));
    return result.get();
  }

  @Test
  @DisplayName("017: the store supports scheduling")
  void schedulingSupported() {
    assertThat(log().supportsScheduling()).isTrue();
  }

  @Test
  @DisplayName(
      "017: a scheduled message is not leasable before its notBefore, and leasable from then on")
  void notLeasedBeforeDue() {
    Instant due = T0.plus(Duration.ofMinutes(15));
    appendCommitted(scheduled("s1", due), scheduledCommand("saga-1", due));

    assertThat(leaseIds("c", T0)).isEmpty();
    assertThat(leaseIds("c", due.minusMillis(1))).isEmpty();
    assertThat(leaseIds("c", due))
        .containsExactlyInAnyOrder(
            "s1", CommandId.of("saga-1", "step", Paid.class.getName(), 7).value());
  }

  @Test
  @DisplayName("017: a scheduled message appended in a rolled-back transaction is never stored")
  void scheduledRollback() {
    LocalTransaction tx = transactions().begin();
    log().append(tx, List.of(scheduled("s1", T0)));
    tx.rollback();
    assertThat(leaseIds("c", T0.plus(Duration.ofDays(1)))).isEmpty();
  }

  @Test
  @DisplayName("017: a message not yet due never holds back a later message")
  void scheduledDoesNotBlock() {
    appendCommitted(
        scheduled("s1", T0.plus(Duration.ofHours(2))), event("a", "k1"), event("b", null));
    assertThat(leaseIds("c", T0)).containsExactly("a", "b");
  }

  @Test
  @DisplayName("017: overdue messages are all leasable at once, in position order")
  void overdueInPositionOrder() {
    appendCommitted(scheduled("late", T0.plusSeconds(60)), scheduled("early", T0.plusSeconds(10)));
    assertThat(leaseIds("c", T0.plus(Duration.ofDays(3)))).containsExactly("late", "early");
  }

  @Test
  @DisplayName("017: cancel withdraws pending messages, due or not, and reports what it cancelled")
  void cancelPending() {
    appendCommitted(scheduled("future", T0.plus(Duration.ofHours(1))), scheduled("due", T0));

    assertThat(cancelCommitted(T0, "future", "due", "unknown"))
        .containsExactlyInAnyOrder("future", "due");

    assertThat(leaseIds("c", T0.plus(Duration.ofDays(1)))).isEmpty();
    List<StoredMessage> cancelled =
        log().query(MessageQuery.builder().statuses(MessageStatus.CANCELLED).build());
    assertThat(cancelled)
        .extracting(StoredMessage::messageId)
        .containsExactlyInAnyOrder("future", "due");
    assertThat(cancelled).allSatisfy(message -> assertThat(message.consumedAt()).isEqualTo(T0));
  }

  @Test
  @DisplayName("017: cancel leaves leased, consumed, set-aside and cancelled messages unchanged")
  void cancelLeavesOthers() {
    appendCommitted(
        scheduled("leased", T0),
        scheduled("consumed", T0),
        scheduled("aside", T0),
        scheduled("twice", T0.plusSeconds(60)));
    lease("c", T0, 100);
    log().markConsumed("c", "consumed", T0);
    log().setAside("c", "aside", new DeliveryFailure("x.Y", "boom", T0), "MAX_ATTEMPTS");
    cancelCommitted(T0, "twice");

    assertThat(cancelCommitted(T0, "leased", "consumed", "aside", "twice")).isEmpty();
    assertThat(log().query(MessageQuery.builder().statuses(MessageStatus.UNCONSUMED).build()))
        .extracting(StoredMessage::messageId)
        .containsExactly("leased");
  }

  @Test
  @DisplayName("017: a message whose lease expired can be cancelled")
  void cancelAfterLeaseExpiry() {
    appendCommitted(scheduled("s1", T0));
    lease("c", T0, 100);
    assertThat(cancelCommitted(T0.plus(LEASE).plusSeconds(1), "s1")).containsExactly("s1");
  }

  @Test
  @DisplayName("017: a cancel in a rolled-back transaction cancels nothing")
  void cancelRollback() {
    appendCommitted(scheduled("s1", T0));
    LocalTransaction tx = transactions().begin();
    log().cancel(tx, List.of("s1"), T0);
    tx.rollback();
    assertThat(leaseIds("c", T0)).containsExactly("s1");
  }

  @Test
  @DisplayName(
      "017: leaseholder writes on a cancelled message lose the lease, and retention removes it")
  void cancelledIsTerminal() {
    appendCommitted(scheduled("s1", T0));
    lease("c", T0, 100);
    cancelCommitted(T0.plus(LEASE).plusSeconds(1), "s1");

    assertThatThrownBy(() -> log().markConsumed("c", "s1", T0))
        .isInstanceOf(LeaseLostException.class);
    assertThat(log().purgeConsumed(T0.plus(Duration.ofDays(1)), 100)).isEqualTo(1);
    assertThat(log().query(MessageQuery.builder().build())).isEmpty();
  }

  // ---- specs/013-active-standby-relay: leadership (contracts/leader-election-spi.md) ----

  private Optional<LeaderLease> acquire(String candidate, Instant now) {
    return log().leaderElection().tryAcquire(candidate, "host-" + candidate, now, LEADERSHIP);
  }

  @Test
  @DisplayName("013 C1: the first acquisition on an empty store gets token 1 and is current")
  void acquireOnEmpty() {
    assertThat(log().leaderElection().current()).isEmpty();

    LeaderLease lease = acquire("A", T0).orElseThrow();

    assertThat(lease).isEqualTo(new LeaderLease("A", "host-A", 1, T0, T0.plus(LEADERSHIP)));
    assertThat(log().leaderElection().current()).contains(lease);
    assertThat(log().leaderElection()).isSameAs(log().leaderElection());
  }

  @Test
  @DisplayName("013 C2: no one acquires an unexpired leadership, not even its holder")
  void acquireRefusedWhileHeld() {
    acquire("A", T0);

    assertThat(acquire("B", T0.plus(LEADERSHIP).minusMillis(1))).isEmpty();
    assertThat(acquire("A", T0.plusSeconds(1))).isEmpty();
  }

  @Test
  @DisplayName("013 C3: an expired leadership is acquired with a higher token")
  void acquireAfterExpiry() {
    LeaderLease first = acquire("A", T0).orElseThrow();

    LeaderLease second = acquire("B", T0.plus(LEADERSHIP)).orElseThrow();

    assertThat(second.holderId()).isEqualTo("B");
    assertThat(second.fencingToken()).isGreaterThan(first.fencingToken());
    assertThat(log().leaderElection().current()).contains(second);
  }

  @Test
  @DisplayName("013 C4: the holder renews with the same token")
  void renewByHolder() {
    LeaderLease lease = acquire("A", T0).orElseThrow();

    LeaderLease renewed =
        log().leaderElection().renew(lease, T0.plusSeconds(10), LEADERSHIP).orElseThrow();

    assertThat(renewed.fencingToken()).isEqualTo(lease.fencingToken());
    assertThat(renewed.acquiredAt()).isEqualTo(T0);
    assertThat(renewed.expiresAt()).isEqualTo(T0.plusSeconds(10).plus(LEADERSHIP));
    assertThat(acquire("B", T0.plus(LEADERSHIP))).isEmpty();
  }

  @Test
  @DisplayName("013 C5: a renewal after a takeover fails and leaves the new holder current")
  void renewAfterTakeover() {
    LeaderLease old = acquire("A", T0).orElseThrow();
    LeaderLease successor = acquire("B", T0.plus(LEADERSHIP)).orElseThrow();

    assertThat(log().leaderElection().renew(old, T0.plus(LEADERSHIP), LEADERSHIP)).isEmpty();
    assertThat(log().leaderElection().current()).contains(successor);
  }

  @Test
  @DisplayName("013 C6: an expired lease is not renewed, even with nobody else holding it")
  void renewAfterExpiry() {
    LeaderLease lease = acquire("A", T0).orElseThrow();

    assertThat(log().leaderElection().renew(lease, T0.plus(LEADERSHIP), LEADERSHIP)).isEmpty();
    assertThat(acquire("A", T0.plus(LEADERSHIP)).orElseThrow().fencingToken())
        .isGreaterThan(lease.fencingToken());
  }

  @Test
  @DisplayName("013 C7: a release lets another relay acquire at once")
  void releaseHandsOver() {
    LeaderLease lease = acquire("A", T0).orElseThrow();

    log().leaderElection().release(lease, T0.plusSeconds(3));

    LeaderLease next = acquire("B", T0.plusSeconds(3)).orElseThrow();
    assertThat(next.fencingToken()).isGreaterThan(lease.fencingToken());
  }

  @Test
  @DisplayName("013 C8: releasing a stale lease changes nothing")
  void releaseStale() {
    LeaderLease old = acquire("A", T0).orElseThrow();
    LeaderLease successor = acquire("B", T0.plus(LEADERSHIP)).orElseThrow();

    log().leaderElection().release(old, T0.plus(LEADERSHIP).plusSeconds(1));

    assertThat(log().leaderElection().current()).contains(successor);
    assertThat(acquire("C", T0.plus(LEADERSHIP).plusSeconds(1))).isEmpty();
  }

  @Test
  @DisplayName("013 C9: a lease with a stale token is refused and changes no message")
  void leaseWithStaleToken() {
    appendCommitted(event("a", "k1"));
    LeaderLease old = acquire("A", T0).orElseThrow();
    acquire("B", T0.plus(LEADERSHIP));

    assertThatThrownBy(() -> log().lease(old, T0.plus(LEADERSHIP), LEASE, 10))
        .isInstanceOf(LeadershipLostException.class)
        .satisfies(e -> assertThat(((LeadershipLostException) e).staleLease()).isEqualTo(old));
    assertThat(log().query(MessageQuery.builder().build()))
        .singleElement()
        .satisfies(
            m -> {
              assertThat(m.attempts()).isZero();
              assertThat(m.leasedBy()).isNull();
            });
  }

  @Test
  @DisplayName("013 C10: a lease with an expired leadership is refused")
  void leaseWithExpiredLeadership() {
    appendCommitted(event("a", "k1"));
    LeaderLease lease = acquire("A", T0).orElseThrow();

    assertThatThrownBy(() -> log().lease(lease, T0.plus(LEADERSHIP), LEASE, 10))
        .isInstanceOf(LeadershipLostException.class);
    assertThat(log().lease(lease, T0.plus(LEADERSHIP).minusMillis(1), LEASE, 10).readable())
        .extracting(StoredMessage::leasedBy)
        .containsExactly("A");
  }

  @Test
  @DisplayName("013 C11: of two concurrent acquisitions exactly one succeeds")
  void concurrentAcquisition() throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      for (int round = 0; round < 10; round++) {
        Instant now = T0.plus(LEADERSHIP.multipliedBy(round));
        CountDownLatch start = new CountDownLatch(1);
        Future<Optional<LeaderLease>> first =
            pool.submit(
                () -> {
                  start.await();
                  return acquire("A", now);
                });
        Future<Optional<LeaderLease>> second =
            pool.submit(
                () -> {
                  start.await();
                  return acquire("B", now);
                });
        start.countDown();

        assertThat(first.get().isPresent() ^ second.get().isPresent())
            .as("round %d: exactly one winner", round)
            .isTrue();
      }
    } finally {
      pool.shutdownNow();
    }
  }

  // --- 021: appendIfAbsent and reschedule (contracts/message-store-append-if-absent.md) ---

  protected static NewMessage keyedCommand(String key) {
    return keyedCommand(key, null);
  }

  protected static NewMessage keyedCommand(String key, Instant notBefore) {
    CommandId commandId = CommandId.keyed(Paid.class, IdempotencyKey.of(key));
    return new NewMessage(
        commandId.value(),
        MessageKind.COMMAND,
        Paid.class.getName(),
        new Paid("o-" + key, 3),
        commandId,
        null,
        null,
        null,
        T0,
        Map.of(),
        notBefore);
  }

  private static String idOf(String key) {
    return CommandId.keyed(Paid.class, IdempotencyKey.of(key)).value();
  }

  protected Set<String> appendIfAbsentCommitted(NewMessage... entries) {
    AtomicReference<Set<String>> skipped = new AtomicReference<>();
    inTransaction(tx -> skipped.set(log().appendIfAbsent(tx, List.of(entries))));
    return skipped.get();
  }

  private boolean rescheduleCommitted(String messageId, Instant notBefore, Instant at) {
    AtomicReference<Boolean> moved = new AtomicReference<>();
    inTransaction(tx -> moved.set(log().reschedule(tx, messageId, notBefore, at)));
    return moved.get();
  }

  private List<StoredMessage> stored(String messageId) {
    return log().query(MessageQuery.builder().includePayload(true).build()).stream()
        .filter(message -> message.messageId().equals(messageId))
        .toList();
  }

  @Test
  @DisplayName("021 A1: appendIfAbsent of a new id stores it as append would")
  void appendIfAbsentNew() {
    assertThat(appendIfAbsentCommitted(keyedCommand("k"))).isEmpty();

    LeasedMessages leased = lease("c", T0, 10);
    assertThat(leased.readable())
        .singleElement()
        .satisfies(
            message -> {
              assertThat(message.messageId()).isEqualTo(idOf("k"));
              assertThat(message.kind()).isEqualTo(MessageKind.COMMAND);
              assertThat(message.payload()).isEqualTo(new Paid("o-k", 3));
              assertThat(message.commandId())
                  .isEqualTo(CommandId.keyed(Paid.class, IdempotencyKey.of("k")));
              assertThat(message.commandId().keyed()).isTrue();
            });
  }

  @Test
  @DisplayName("021 A2: the same id again, still unconsumed, is skipped and the first stays")
  void appendIfAbsentUnconsumed() {
    appendIfAbsentCommitted(keyedCommand("k"));
    NewMessage again = keyedCommand("k");
    NewMessage changed =
        new NewMessage(
            again.messageId(),
            again.kind(),
            again.payloadType(),
            new Paid("other", 99),
            again.commandId(),
            null,
            null,
            null,
            T0);

    assertThat(appendIfAbsentCommitted(changed)).containsExactly(idOf("k"));
    assertThat(stored(idOf("k")))
        .singleElement()
        .extracting(StoredMessage::payload)
        .isEqualTo(new Paid("o-k", 3));
  }

  @Test
  @DisplayName("021 A3: the same id, consumed or set aside, is skipped; status unchanged")
  void appendIfAbsentFinished() {
    appendIfAbsentCommitted(keyedCommand("consumed"), keyedCommand("aside"));
    lease("c", T0, 10);
    log().markConsumed("c", idOf("consumed"), T0);
    log().setAside("c", idOf("aside"), new DeliveryFailure("x.Y", "boom", T0), "MAX_ATTEMPTS");

    assertThat(appendIfAbsentCommitted(keyedCommand("consumed"), keyedCommand("aside")))
        .containsExactlyInAnyOrder(idOf("consumed"), idOf("aside"));
    assertThat(stored(idOf("consumed")))
        .extracting(StoredMessage::status)
        .containsExactly(MessageStatus.CONSUMED);
    assertThat(stored(idOf("aside")))
        .extracting(StoredMessage::status)
        .containsExactly(MessageStatus.SET_ASIDE);
  }

  @Test
  @DisplayName(
      "SF-26: the id of a cancelled message is stored again with the new values, after later"
          + " messages, and is leasable when due")
  void appendIfAbsentRevivesCancelled() {
    appendIfAbsentCommitted(keyedCommand("k", T0.plusSeconds(60)));
    cancelCommitted(T0, idOf("k"));
    appendCommitted(scheduled("later", T0.plusSeconds(10)));
    NewMessage again = keyedCommand("k", T0.plusSeconds(30));
    NewMessage changed =
        new NewMessage(
            again.messageId(),
            again.kind(),
            again.payloadType(),
            new Paid("other", 99),
            again.commandId(),
            null,
            null,
            null,
            T0.plusSeconds(5),
            Map.of(),
            T0.plusSeconds(30));

    assertThat(appendIfAbsentCommitted(changed)).isEmpty();

    assertThat(stored(idOf("k")))
        .singleElement()
        .satisfies(
            message -> {
              assertThat(message.status()).isEqualTo(MessageStatus.UNCONSUMED);
              assertThat(message.payload()).isEqualTo(new Paid("other", 99));
              assertThat(message.consumedAt()).isNull();
              assertThat(message.attempts()).isZero();
            });
    assertThat(leaseIds("c", T0.plusSeconds(20))).containsExactly("later");
    assertThat(leaseIds("c", T0.plusSeconds(40))).containsExactly(idOf("k"));
  }

  @Test
  @DisplayName("SF-26: a revival that rolls back leaves the message cancelled")
  void appendIfAbsentRevivalRollback() {
    appendIfAbsentCommitted(keyedCommand("k", T0.plusSeconds(60)));
    cancelCommitted(T0, idOf("k"));

    LocalTransaction tx = transactions().begin();
    assertThat(log().appendIfAbsent(tx, List.of(keyedCommand("k")))).isEmpty();
    tx.rollback();

    assertThat(stored(idOf("k")))
        .extracting(StoredMessage::status)
        .containsExactly(MessageStatus.CANCELLED);
  }

  @Test
  @DisplayName("021 A4: after purgeConsumed removed it, the id is stored again")
  void appendIfAbsentAfterPurge() {
    appendIfAbsentCommitted(keyedCommand("k"));
    lease("c", T0, 10);
    log().markConsumed("c", idOf("k"), T0);
    assertThat(log().purgeConsumed(T0.plusSeconds(1), 100)).isEqualTo(1);

    assertThat(appendIfAbsentCommitted(keyedCommand("k"))).isEmpty();
    assertThat(stored(idOf("k")))
        .extracting(StoredMessage::status)
        .containsExactly(MessageStatus.UNCONSUMED);
  }

  @Test
  @DisplayName("021 A5: two entries with the same id in one call store one")
  void appendIfAbsentTwiceInOneCall() {
    assertThat(appendIfAbsentCommitted(keyedCommand("k"), keyedCommand("k")))
        .containsExactly(idOf("k"));
    assertThat(stored(idOf("k"))).hasSize(1);
  }

  @Test
  @DisplayName("021 A6: two concurrent transactions append the same id: one row, no exception")
  void appendIfAbsentConcurrent() throws Exception {
    assertThat(concurrentAppendIfAbsent(true)).isEqualTo(Set.of(idOf("k")));
    assertThat(stored(idOf("k"))).hasSize(1);
  }

  @Test
  @DisplayName(
      "021 A7: if the first of two concurrent transactions rolls back, the second stores it")
  void appendIfAbsentConcurrentRollback() throws Exception {
    assertThat(concurrentAppendIfAbsent(false)).isEmpty();
    assertThat(stored(idOf("k"))).hasSize(1);
  }

  /**
   * The first transaction appends and waits; the second appends the same id while the first is
   * still open (a database blocks it on the row), then the first commits or rolls back.
   *
   * @return what the second transaction's call skipped
   */
  private Set<String> concurrentAppendIfAbsent(boolean firstCommits) throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      CountDownLatch firstAppended = new CountDownLatch(1);
      CountDownLatch finishFirst = new CountDownLatch(1);
      Future<Set<String>> first =
          pool.submit(
              () -> {
                LocalTransaction tx = transactions().begin();
                Set<String> skipped = log().appendIfAbsent(tx, List.of(keyedCommand("k")));
                firstAppended.countDown();
                finishFirst.await();
                if (firstCommits) {
                  tx.commit();
                } else {
                  tx.rollback();
                }
                return skipped;
              });
      assertThat(firstAppended.await(10, TimeUnit.SECONDS)).isTrue();
      Future<Set<String>> second =
          pool.submit(
              () -> {
                LocalTransaction tx = transactions().begin();
                try {
                  Set<String> skipped = log().appendIfAbsent(tx, List.of(keyedCommand("k")));
                  tx.commit();
                  return skipped;
                } catch (RuntimeException e) {
                  tx.rollback();
                  throw e;
                }
              });
      Thread.sleep(200);
      finishFirst.countDown();

      assertThat(first.get(10, TimeUnit.SECONDS)).isEmpty();
      return second.get(10, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  @DisplayName("021 A8: appendIfAbsent then rollback stores nothing and leaves the id free")
  void appendIfAbsentRollback() {
    LocalTransaction tx = transactions().begin();
    assertThat(log().appendIfAbsent(tx, List.of(keyedCommand("k")))).isEmpty();
    tx.rollback();

    assertThat(stored(idOf("k"))).isEmpty();
    assertThat(appendIfAbsentCommitted(keyedCommand("k"))).isEmpty();
  }

  @Test
  @DisplayName("021 A9: append of an id stored by appendIfAbsent still throws")
  void appendAfterAppendIfAbsent() {
    appendIfAbsentCommitted(keyedCommand("k"));

    assertThatThrownBy(() -> appendCommitted(keyedCommand("k")))
        .isInstanceOf(DuplicateMessageException.class);
  }

  @Test
  @DisplayName("021 R1: reschedule of a pending scheduled message moves its due time")
  void reschedulePending() {
    Instant first = T0.plus(Duration.ofHours(1));
    Instant moved = T0.plus(Duration.ofHours(2));
    appendIfAbsentCommitted(keyedCommand("k", first));

    assertThat(rescheduleCommitted(idOf("k"), moved, T0)).isTrue();

    assertThat(leaseIds("c", first)).isEmpty();
    assertThat(leaseIds("c", moved.minusMillis(1))).isEmpty();
    assertThat(leaseIds("c", moved)).containsExactly(idOf("k"));
  }

  @Test
  @DisplayName("021 R2: reschedule to a past time makes it due at once")
  void rescheduleToThePast() {
    appendIfAbsentCommitted(keyedCommand("k", T0.plus(Duration.ofHours(1))));

    assertThat(rescheduleCommitted(idOf("k"), T0.minusSeconds(60), T0)).isTrue();

    assertThat(leaseIds("c", T0)).containsExactly(idOf("k"));
  }

  @Test
  @DisplayName(
      "021 R3: reschedule of a leased, consumed, set-aside, cancelled or unknown id: false")
  void rescheduleOthers() {
    appendCommitted(
        scheduled("leased", T0),
        scheduled("consumed", T0),
        scheduled("aside", T0),
        scheduled("cancelled", T0.plusSeconds(60)));
    lease("c", T0, 100);
    log().markConsumed("c", "consumed", T0);
    log().setAside("c", "aside", new DeliveryFailure("x.Y", "boom", T0), "MAX_ATTEMPTS");
    cancelCommitted(T0, "cancelled");
    Instant later = T0.plus(Duration.ofHours(1));

    for (String id : List.of("leased", "consumed", "aside", "cancelled", "unknown")) {
      assertThat(rescheduleCommitted(id, later, T0)).as(id).isFalse();
    }
    assertThat(stored("leased"))
        .singleElement()
        .satisfies(message -> assertThat(message.nextAttemptAt()).isEqualTo(T0));
  }

  @Test
  @DisplayName("021 R4: reschedule of a pending message with no due time: false")
  void rescheduleUnscheduled() {
    appendIfAbsentCommitted(keyedCommand("k"));

    assertThat(rescheduleCommitted(idOf("k"), T0.plus(Duration.ofHours(1)), T0)).isFalse();
    assertThat(leaseIds("c", T0)).containsExactly(idOf("k"));
  }

  @Test
  @DisplayName("021 R5: reschedule of a pending message that failed an attempt: false")
  void rescheduleAfterAttempt() {
    appendIfAbsentCommitted(keyedCommand("k", T0));
    lease("c", T0, 10);
    Instant retryAt = T0.plusSeconds(30);
    log().recordFailure("c", idOf("k"), new DeliveryFailure("x.Y", "boom", T0), retryAt);

    assertThat(rescheduleCommitted(idOf("k"), T0.plus(Duration.ofHours(1)), T0.plusSeconds(1)))
        .isFalse();
    assertThat(stored(idOf("k")))
        .singleElement()
        .satisfies(message -> assertThat(message.nextAttemptAt()).isEqualTo(retryAt));
  }

  @Test
  @DisplayName("021 R6: reschedule then rollback leaves the due time unchanged")
  void rescheduleRollback() {
    Instant first = T0.plus(Duration.ofHours(1));
    appendIfAbsentCommitted(keyedCommand("k", first));

    LocalTransaction tx = transactions().begin();
    assertThat(log().reschedule(tx, idOf("k"), T0.plus(Duration.ofHours(5)), T0)).isTrue();
    tx.rollback();

    assertThat(leaseIds("c", first)).containsExactly(idOf("k"));
  }

  // --- 023: operator writes (contracts/message-store-spi.md) ---

  private static final Instant LATER = T0.plusSeconds(60);

  private static OperatorAction action(OperatorActionKind kind) {
    return new OperatorAction(kind, "alice", "fixed downstream", LATER);
  }

  /** Leases {@code messageId} and sets it aside in a transaction with {@code reaction}. */
  private void setAsideWith(String messageId, CommandFailureReaction reaction) {
    lease("c", T0, 100);
    DeliveryFailure failure = new DeliveryFailure("x.Boom", "boom", T0.plusSeconds(1));
    inTransaction(tx -> log().setAside(tx, "c", messageId, failure, "MAX_ATTEMPTS", reaction));
  }

  private StoredMessage only(String messageId) {
    return log().find(messageId).orElseThrow();
  }

  @Test
  @DisplayName("023 M1: a set-aside records when and the sender's reaction")
  void setAsideRecordsReaction() {
    appendCommitted(command("s-9"));
    String id = command("s-9").messageId();

    setAsideWith(id, CommandFailureReaction.IGNORED);

    StoredMessage aside = only(id);
    assertThat(aside.status()).isEqualTo(MessageStatus.SET_ASIDE);
    assertThat(aside.setAsideAt()).isEqualTo(T0.plusSeconds(1));
    assertThat(aside.senderReaction()).isEqualTo(CommandFailureReaction.IGNORED);
    assertThat(aside.operatorAction()).isNull();
  }

  @Test
  @DisplayName("023 M2: find returns the message with its payload; an unknown id is empty")
  void findOne() {
    appendCommitted(event("a", "k"));

    assertThat(only("a").payload()).isEqualTo(new Paid("o-a", 10));
    assertThat(log().find("missing")).isEmpty();
  }

  @Test
  @DisplayName("023 M3: queries filter by kind and page after a position")
  void queryKindAndCursor() {
    appendCommitted(event("a", "k1"), command("s-1"), event("b", "k2"));

    List<StoredMessage> events =
        log().query(MessageQuery.builder().kind(MessageKind.EVENT).build());
    assertThat(events).extracting(StoredMessage::messageId).containsExactly("a", "b");

    long first = events.get(0).position();
    assertThat(log().query(MessageQuery.builder().afterPosition(first).build()))
        .extracting(StoredMessage::messageId)
        .containsExactly(command("s-1").messageId(), "b");
  }

  @Test
  @DisplayName("023 M4: redelivering a set-aside event makes it leasable now, operator recorded")
  void redeliverEvent() {
    appendCommitted(event("a", "k"));
    lease("c", T0, 10);
    log().setAside("c", "a", new DeliveryFailure("x.Boom", "boom", T0), "MAX_ATTEMPTS");

    MessageOperationResult result =
        log().redeliver("a", action(OperatorActionKind.REDELIVERED), LATER);

    assertThat(result).isInstanceOf(MessageOperationResult.Applied.class);
    StoredMessage after = only("a");
    assertThat(after.status()).isEqualTo(MessageStatus.UNCONSUMED);
    assertThat(after.attempts()).isZero();
    assertThat(after.setAsideAt()).isNull();
    assertThat(after.setAsideReason()).isNull();
    assertThat(after.lastFailure()).isNotNull();
    assertThat(after.operatorAction()).isEqualTo(action(OperatorActionKind.REDELIVERED));
    assertThat(leaseIds("c2", LATER)).containsExactly("a");
  }

  @Test
  @DisplayName("023 M5: a saga-scoped command whose sender reacted is not redelivered")
  void redeliverRefusedAfterReaction() {
    appendCommitted(command("s-9"));
    String id = command("s-9").messageId();
    setAsideWith(id, CommandFailureReaction.SENDER_REACTED);

    MessageOperationResult result =
        log().redeliver(id, action(OperatorActionKind.REDELIVERED), LATER);

    assertThat(result)
        .isEqualTo(
            new MessageOperationResult.NotApplied(
                MessageRejection.SENDER_REACTED, MessageStatus.SET_ASIDE, "s-9"));
    assertThat(only(id).status()).isEqualTo(MessageStatus.SET_ASIDE);
    assertThat(only(id).operatorAction()).isNull();
  }

  @Test
  @DisplayName("023 M6: a saga-scoped command with no recorded reaction is not redelivered")
  void redeliverRefusedWhenUnknown() {
    appendCommitted(command("s-9"));
    String id = command("s-9").messageId();
    lease("c", T0, 10);
    log().setAside("c", id, new DeliveryFailure("x.Boom", "boom", T0), "MAX_ATTEMPTS");

    assertThat(log().redeliver(id, action(OperatorActionKind.REDELIVERED), LATER))
        .isEqualTo(
            new MessageOperationResult.NotApplied(
                MessageRejection.SENDER_REACTION_UNKNOWN, MessageStatus.SET_ASIDE, "s-9"));
  }

  @Test
  @DisplayName("023 M7: an ignored saga-scoped report and an announced command are redelivered")
  void redeliverAllowedWithoutReaction() {
    appendCommitted(command("s-9"));
    appendIfAbsentCommitted(keyedCommand("k"));
    String sagaScoped = command("s-9").messageId();
    setAsideWith(sagaScoped, CommandFailureReaction.IGNORED);
    inTransaction(
        tx ->
            log()
                .setAside(
                    tx,
                    "c",
                    idOf("k"),
                    new DeliveryFailure("x.Boom", "boom", T0),
                    "FINAL_FAILURE",
                    CommandFailureReaction.ANNOUNCED));

    assertThat(log().redeliver(sagaScoped, action(OperatorActionKind.REDELIVERED), LATER).applied())
        .isTrue();
    assertThat(log().redeliver(idOf("k"), action(OperatorActionKind.REDELIVERED), LATER).applied())
        .isTrue();
    assertThat(only(sagaScoped).senderReaction()).isEqualTo(CommandFailureReaction.IGNORED);
  }

  @Test
  @DisplayName("023 M8: a message that is not set aside, or unknown, is not touched")
  void operatorWrongStatus() {
    appendCommitted(event("a", "k"));

    assertThat(log().redeliver("a", action(OperatorActionKind.REDELIVERED), LATER))
        .isEqualTo(MessageOperationResult.NotApplied.wrongStatus(MessageStatus.UNCONSUMED));
    assertThat(log().discard("a", action(OperatorActionKind.DISCARDED), LATER))
        .isEqualTo(MessageOperationResult.NotApplied.wrongStatus(MessageStatus.UNCONSUMED));
    assertThat(log().discard("missing", action(OperatorActionKind.DISCARDED), LATER))
        .isEqualTo(MessageOperationResult.NotApplied.of(MessageRejection.NOT_FOUND));
    assertThat(only("a").operatorAction()).isNull();
  }

  @Test
  @DisplayName("023 M9: a discarded message is cancelled, recorded and never leased")
  void discard() {
    appendCommitted(command("s-9"));
    String id = command("s-9").messageId();
    setAsideWith(id, CommandFailureReaction.SENDER_REACTED);

    assertThat(log().discard(id, action(OperatorActionKind.DISCARDED), LATER).applied()).isTrue();

    StoredMessage after = only(id);
    assertThat(after.status()).isEqualTo(MessageStatus.CANCELLED);
    assertThat(after.isDiscarded()).isTrue();
    assertThat(after.consumedAt()).isEqualTo(LATER);
    assertThat(after.operatorAction()).isEqualTo(action(OperatorActionKind.DISCARDED));
    assertThat(leaseIds("c2", LATER.plusSeconds(1))).isEmpty();
    assertThat(log().discard(id, action(OperatorActionKind.DISCARDED), LATER))
        .isEqualTo(MessageOperationResult.NotApplied.wrongStatus(MessageStatus.CANCELLED));
  }

  @Test
  @DisplayName("023 M10: a discarded keyed id is not revived by a keyed append")
  void discardedKeyedIdStays() {
    appendIfAbsentCommitted(keyedCommand("k"));
    setAsideWith(idOf("k"), CommandFailureReaction.ANNOUNCED);
    log().discard(idOf("k"), action(OperatorActionKind.DISCARDED), LATER);

    assertThat(appendIfAbsentCommitted(keyedCommand("k"))).containsExactly(idOf("k"));
    assertThat(only(idOf("k")).status()).isEqualTo(MessageStatus.CANCELLED);
  }

  @Test
  @DisplayName("023 M11: retention removes a discarded message")
  void purgeDiscarded() {
    appendCommitted(event("a", "k"));
    lease("c", T0, 10);
    log().setAside("c", "a", new DeliveryFailure("x.Boom", "boom", T0), "MAX_ATTEMPTS");
    log().discard("a", action(OperatorActionKind.DISCARDED), LATER);

    assertThat(log().purgeConsumed(LATER.plusSeconds(1), 10)).isEqualTo(1);
    assertThat(log().find("a")).isEmpty();
  }

  @Test
  @DisplayName("023 M12: a later set-aside never replaces a stored SENDER_REACTED")
  void reactionNotDowngraded() {
    appendCommitted(command("s-9"));
    String id = command("s-9").messageId();
    setAsideWith(id, CommandFailureReaction.SENDER_REACTED);
    log().redeliver(id, T0.plusSeconds(2)); // the 007 redelivery, which checks nothing

    lease("c", T0.plusSeconds(3), 10);
    inTransaction(
        tx ->
            log()
                .setAside(
                    tx,
                    "c",
                    id,
                    new DeliveryFailure("x.Boom", "boom", T0.plusSeconds(4)),
                    "MAX_ATTEMPTS",
                    CommandFailureReaction.IGNORED));

    assertThat(only(id).senderReaction()).isEqualTo(CommandFailureReaction.SENDER_REACTED);
    assertThat(only(id).setAsideAt()).isEqualTo(T0.plusSeconds(4));
  }
}
