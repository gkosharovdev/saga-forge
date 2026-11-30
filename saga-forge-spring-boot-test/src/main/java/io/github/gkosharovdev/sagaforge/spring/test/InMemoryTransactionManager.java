package io.github.gkosharovdev.sagaforge.spring.test;

import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.SmartTransactionObject;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * A transaction manager that holds no resource, for an application under test that has none
 * (research R5): begin, commit and rollback only drive Spring's synchronizations, through which the
 * test mode restores Saga Forge's in-memory state on rollback. Spring Batch's {@code
 * ResourcelessTransactionManager} is the familiar precedent; extending {@link
 * AbstractPlatformTransactionManager} is Spring's documented extension point, the inheritance
 * plan.md justifies.
 *
 * <p>A participant that fails marks the transaction rollback-only, so the outer commit throws
 * {@code UnexpectedRollbackException} as a production manager's does (FR-008, G-ADOPT-13).
 */
final class InMemoryTransactionManager extends AbstractPlatformTransactionManager {

  @Override
  protected Object doGetTransaction() {
    return new InMemoryTransaction((Resource) TransactionSynchronizationManager.getResource(this));
  }

  @Override
  protected boolean isExistingTransaction(Object transaction) {
    return ((InMemoryTransaction) transaction).resource != null;
  }

  @Override
  protected void doBegin(Object transaction, TransactionDefinition definition) {
    Resource resource = new Resource();
    TransactionSynchronizationManager.bindResource(this, resource);
    ((InMemoryTransaction) transaction).resource = resource;
  }

  @Override
  protected Object doSuspend(Object transaction) {
    ((InMemoryTransaction) transaction).resource = null;
    return TransactionSynchronizationManager.unbindResource(this);
  }

  @Override
  protected void doResume(Object transaction, Object suspendedResources) {
    TransactionSynchronizationManager.bindResource(this, suspendedResources);
  }

  @Override
  protected void doCommit(DefaultTransactionStatus status) {
    // Nothing is held; the synchronizations did the work.
  }

  @Override
  protected void doRollback(DefaultTransactionStatus status) {
    // Nothing is held; the synchronizations restore Saga Forge's state.
  }

  @Override
  protected void doSetRollbackOnly(DefaultTransactionStatus status) {
    ((InMemoryTransaction) status.getTransaction()).resource.rollbackOnly = true;
  }

  @Override
  protected void doCleanupAfterCompletion(Object transaction) {
    InMemoryTransaction completed = (InMemoryTransaction) transaction;
    if (TransactionSynchronizationManager.getResource(this) == completed.resource) {
      TransactionSynchronizationManager.unbindResource(this);
    }
    completed.resource = null;
  }

  /** What one physical transaction shares among its participants. */
  private static final class Resource {
    private volatile boolean rollbackOnly;
  }

  private static final class InMemoryTransaction implements SmartTransactionObject {

    private Resource resource;

    private InMemoryTransaction(Resource resource) {
      this.resource = resource;
    }

    @Override
    public boolean isRollbackOnly() {
      return resource != null && resource.rollbackOnly;
    }

    @Override
    public void flush() {
      // Nothing to flush.
    }
  }
}
