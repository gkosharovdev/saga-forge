package io.github.gkosharovdev.sagaforge.test;

import io.github.gkosharovdev.sagaforge.core.spi.LocalTransaction;
import io.github.gkosharovdev.sagaforge.core.spi.TransactionBoundary;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The fixture's local transactions: one per thread, never nested. A {@link
 * InMemorySagaInfrastructure.Snapshot} is taken at {@code begin()} and restored on rollback, so a
 * rolled-back attempt leaves nothing behind (research §3, §6).
 */
final class FixtureTransactions implements TransactionBoundary {

  private final Supplier<InMemorySagaInfrastructure.Snapshot> snapshots;
  private final ThreadLocal<Transaction> active = new ThreadLocal<>();

  /**
   * @param snapshots takes the snapshot a transaction restores on rollback
   */
  FixtureTransactions(Supplier<InMemorySagaInfrastructure.Snapshot> snapshots) {
    this.snapshots = snapshots;
  }

  @Override
  public LocalTransaction begin() {
    if (active.get() != null) {
      throw new IllegalStateException(
          "a transaction is already active on this thread; the saga test fixture"
              + " never suspends one");
    }
    Transaction transaction = new Transaction(snapshots.get());
    active.set(transaction);
    return transaction;
  }

  @Override
  public Optional<LocalTransaction> current() {
    return Optional.ofNullable(active.get());
  }

  final class Transaction implements LocalTransaction {

    private final InMemorySagaInfrastructure.Snapshot snapshot;
    private boolean rollbackOnly;
    private boolean ended;

    private Transaction(InMemorySagaInfrastructure.Snapshot snapshot) {
      this.snapshot = snapshot;
    }

    @Override
    public void commit() {
      requireActive();
      if (rollbackOnly) {
        rollBack();
        throw new IllegalStateException("the transaction is rollback-only; it was rolled back");
      }
      end();
    }

    @Override
    public void rollback() {
      requireActive();
      rollBack();
    }

    @Override
    public void setRollbackOnly() {
      requireActive();
      rollbackOnly = true;
    }

    @Override
    public boolean isRollbackOnly() {
      return rollbackOnly;
    }

    @Override
    public <R> Optional<R> resource(Class<R> type) {
      if (type == null) {
        throw new IllegalArgumentException("type must not be null");
      }
      return Optional.empty();
    }

    private void rollBack() {
      snapshot.restore();
      end();
    }

    private void end() {
      ended = true;
      active.remove();
    }

    private void requireActive() {
      if (ended) {
        throw new IllegalStateException("the transaction has already ended");
      }
    }
  }
}
