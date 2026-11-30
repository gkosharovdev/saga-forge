package io.github.gkosharovdev.sagaforge.spring.test;

import io.github.gkosharovdev.sagaforge.core.spi.LocalTransaction;
import io.github.gkosharovdev.sagaforge.core.spi.TransactionBoundary;
import io.github.gkosharovdev.sagaforge.test.InMemorySagaInfrastructure;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Saga Forge's {@link TransactionBoundary} in the test mode (research R5, R7), over whichever
 * {@link PlatformTransactionManager} the context has.
 *
 * <ul>
 *   <li>{@link #begin()} joins the application's transaction ({@code PROPAGATION_REQUIRED}), as in
 *       production; while the infrastructure delivers, which happens in a commit callback, it
 *       begins a new one ({@code PROPAGATION_REQUIRES_NEW}).
 *   <li>The first begin inside a Spring transaction takes a snapshot of the in-memory state and
 *       restores it if that transaction rolls back: the whole state when it joined the
 *       application's transaction, everything but {@code SagaContext} values when it began its own,
 *       as a production rollback leaves those.
 *   <li>Those transactions are serialised across threads by one fair lock, since a snapshot restore
 *       is not isolated from other threads' writes (G-020-05); waiting longer than 10 seconds
 *       fails.
 *   <li>{@code resource(...)} is always empty: no storage needs a connection.
 * </ul>
 */
final class TestTransactionBoundary implements TransactionBoundary {

  static final long LOCK_TIMEOUT_SECONDS = 10;

  private final PlatformTransactionManager transactionManager;
  private final InMemorySagaInfrastructure infrastructure;
  private final ReentrantLock lock = new ReentrantLock(true);
  private volatile Thread holder;
  private final ThreadLocal<Deque<TestTransaction>> active =
      ThreadLocal.withInitial(ArrayDeque::new);

  TestTransactionBoundary(
      PlatformTransactionManager transactionManager, InMemorySagaInfrastructure infrastructure) {
    this.transactionManager = transactionManager;
    this.infrastructure = infrastructure;
  }

  @Override
  public LocalTransaction begin() {
    boolean delivering = infrastructure.isDelivering();
    boolean joinsApplication =
        !delivering && TransactionSynchronizationManager.isActualTransactionActive();
    DefaultTransactionDefinition definition =
        new DefaultTransactionDefinition(
            delivering
                ? TransactionDefinition.PROPAGATION_REQUIRES_NEW
                : TransactionDefinition.PROPAGATION_REQUIRED);
    definition.setName("saga-forge");
    TransactionStatus status = transactionManager.getTransaction(definition);
    try {
      guardFirstBegin(joinsApplication);
    } catch (RuntimeException failure) {
      transactionManager.rollback(status);
      throw failure;
    }
    TestTransaction transaction = new TestTransaction(status);
    active.get().push(transaction);
    return transaction;
  }

  @Override
  public Optional<LocalTransaction> current() {
    return Optional.ofNullable(active.get().peek());
  }

  /** On the first begin in this Spring transaction: lock, snapshot, restore on rollback. */
  private void guardFirstBegin(boolean joinsApplication) {
    boolean guarded =
        TransactionSynchronizationManager.getSynchronizations().stream()
            .anyMatch(RestoreOnRollback.class::isInstance);
    if (guarded) {
      return;
    }
    acquire();
    InMemorySagaInfrastructure.Snapshot snapshot =
        joinsApplication ? infrastructure.snapshot() : infrastructure.unitOfWorkSnapshot();
    TransactionSynchronizationManager.registerSynchronization(new RestoreOnRollback(snapshot));
  }

  private void acquire() {
    Thread waiting = Thread.currentThread();
    try {
      if (!lock.tryLock(LOCK_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        Thread owner = holder;
        throw new IllegalStateException(
            "thread '"
                + waiting.getName()
                + "' waited more than "
                + LOCK_TIMEOUT_SECONDS
                + " s for Saga Forge's in-memory state, held by thread '"
                + (owner == null ? "unknown" : owner.getName())
                + "'; the test mode runs Saga Forge's transactions one at a time");
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(
          "interrupted while waiting for Saga Forge's state", interrupted);
    }
    holder = waiting;
  }

  private void release() {
    if (lock.getHoldCount() == 1) {
      holder = null;
    }
    lock.unlock();
  }

  /** Restores the snapshot if the Spring transaction rolled back, then releases the lock. */
  private final class RestoreOnRollback implements TransactionSynchronization {

    private final InMemorySagaInfrastructure.Snapshot snapshot;

    private RestoreOnRollback(InMemorySagaInfrastructure.Snapshot snapshot) {
      this.snapshot = snapshot;
    }

    @Override
    public void afterCompletion(int status) {
      try {
        if (status != STATUS_COMMITTED) {
          snapshot.restore();
        }
      } finally {
        release();
      }
    }
  }

  private final class TestTransaction implements LocalTransaction {

    private final TransactionStatus status;
    private boolean ended;

    private TestTransaction(TransactionStatus status) {
      this.status = status;
    }

    @Override
    public void commit() {
      end();
      transactionManager.commit(status);
    }

    @Override
    public void rollback() {
      end();
      transactionManager.rollback(status);
    }

    @Override
    public void setRollbackOnly() {
      status.setRollbackOnly();
    }

    @Override
    public boolean isRollbackOnly() {
      return status.isRollbackOnly();
    }

    @Override
    public <R> Optional<R> resource(Class<R> type) {
      if (type == null) {
        throw new IllegalArgumentException("type must not be null");
      }
      return Optional.empty();
    }

    private void end() {
      if (ended) {
        throw new IllegalStateException("the transaction has already ended");
      }
      ended = true;
      Deque<TestTransaction> stack = active.get();
      stack.remove(this);
      if (stack.isEmpty()) {
        active.remove();
      }
    }
  }
}
