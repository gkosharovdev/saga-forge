package io.github.gkosharovdev.sagaforge.spring.test;

import io.github.gkosharovdev.sagaforge.test.InMemorySagaInfrastructure;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Decides whether a message must wait for the Spring transaction on the thread to commit: only
 * inside an active transaction with synchronization, and never while the infrastructure delivers,
 * where the delivery loop picks the message up (research R6, R7).
 */
final class TransactionPhase {

  private final InMemorySagaInfrastructure infrastructure;

  TransactionPhase(InMemorySagaInfrastructure infrastructure) {
    this.infrastructure = infrastructure;
  }

  boolean holdsBack() {
    return !infrastructure.isDelivering()
        && TransactionSynchronizationManager.isSynchronizationActive()
        && TransactionSynchronizationManager.isActualTransactionActive();
  }
}
