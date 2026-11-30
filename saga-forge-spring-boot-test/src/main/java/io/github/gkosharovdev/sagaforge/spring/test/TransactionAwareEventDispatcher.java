package io.github.gkosharovdev.sagaforge.spring.test;

import io.github.gkosharovdev.sagaforge.core.spi.EventDispatcher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Holds an event dispatched inside a Spring transaction until that transaction commits, and drops
 * it on rollback, as a message stored in the transaction would be (research R6); then delivers.
 * Outside a transaction, or while delivering, it dispatches at once. Named after Spring's {@code
 * TransactionAwareCacheDecorator}.
 */
final class TransactionAwareEventDispatcher implements EventDispatcher {

  private final EventDispatcher delegate;
  private final SynchronousDelivery delivery;
  private final TransactionPhase phase;

  TransactionAwareEventDispatcher(
      EventDispatcher delegate, SynchronousDelivery delivery, TransactionPhase phase) {
    this.delegate = delegate;
    this.delivery = delivery;
    this.phase = phase;
  }

  @Override
  public void dispatch(Object domainEvent) {
    if (domainEvent == null) {
      throw new IllegalArgumentException("domainEvent must not be null");
    }
    if (phase.holdsBack()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              delegate.dispatch(domainEvent);
              delivery.deliver();
            }
          });
    } else {
      delegate.dispatch(domainEvent);
      delivery.deliver();
    }
  }

  @Override
  public void registerSagaType(Class<?> sagaClass) {
    delegate.registerSagaType(sagaClass);
  }
}
