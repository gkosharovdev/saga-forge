package io.github.gkosharovdev.sagaforge.spring.test;

import io.github.gkosharovdev.sagaforge.core.spi.Outbox;
import io.github.gkosharovdev.sagaforge.core.spi.OutgoingMessages;
import java.util.Collection;
import java.util.Set;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Releases a batch a unit of work committed only once the Spring transaction it joined commits, and
 * drops it on rollback (research R6); then delivers. Everything else is forwarded unchanged.
 */
final class TransactionAwareOutbox implements Outbox {

  private final Outbox delegate;
  private final SynchronousDelivery delivery;
  private final TransactionPhase phase;

  TransactionAwareOutbox(Outbox delegate, SynchronousDelivery delivery, TransactionPhase phase) {
    this.delegate = delegate;
    this.delivery = delivery;
    this.phase = phase;
  }

  @Override
  public Timing timing() {
    return delegate.timing();
  }

  @Override
  public boolean supportsCommands() {
    return delegate.supportsCommands();
  }

  @Override
  public boolean supportsScheduling() {
    return delegate.supportsScheduling();
  }

  @Override
  public boolean observesRecordedEvents() {
    return delegate.observesRecordedEvents();
  }

  @Override
  public void store(OutgoingMessages batch) {
    delegate.store(batch);
  }

  @Override
  public Set<String> cancel(Collection<String> messageIds) {
    return delegate.cancel(messageIds);
  }

  @Override
  public boolean reschedule(String messageId, java.time.Instant at) {
    return delegate.reschedule(messageId, at);
  }

  @Override
  public void committed(OutgoingMessages batch) {
    if (phase.holdsBack()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              delegate.committed(batch);
              delivery.deliver();
            }
          });
    } else {
      delegate.committed(batch);
      delivery.deliver();
    }
  }
}
