package io.github.gkosharovdev.sagaforge.spring.test;

import io.github.gkosharovdev.sagaforge.core.spi.EventReceiver;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.spring.transport.EventReceiverCustomizer;
import io.github.gkosharovdev.sagaforge.test.InMemorySagaInfrastructure;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Delivers what waits in the in-memory transport on the calling thread (research R7, R10): events
 * to the runtime as the context's {@link EventReceiverCustomizer}s decorate it, in order, and
 * outbox commands to its command receiver. Until the runtime has started it delivers nothing; the
 * lifecycle delivers once after start. A call on a thread that is already delivering returns at
 * once.
 */
final class SynchronousDelivery {

  private final InMemorySagaInfrastructure infrastructure;
  private final ObjectProvider<SagaRuntime> runtime;
  private final ObjectProvider<EventReceiverCustomizer> customizers;
  private volatile EventReceiver receiver;

  SynchronousDelivery(
      InMemorySagaInfrastructure infrastructure,
      ObjectProvider<SagaRuntime> runtime,
      ObjectProvider<EventReceiverCustomizer> customizers) {
    this.infrastructure = infrastructure;
    this.runtime = runtime;
    this.customizers = customizers;
  }

  /** Delivers everything waiting, and what it causes. */
  void deliver() {
    SagaRuntime started = startedRuntime();
    if (started != null) {
      infrastructure.deliverPending(receiver(started), started.commandReceiver());
    }
  }

  /** Delivers what is due at the infrastructure's clock, and what it causes. */
  void deliverDue() {
    SagaRuntime started = startedRuntime();
    if (started != null) {
      infrastructure.deliverDue(receiver(started), started.commandReceiver());
    }
  }

  /** The runtime decorated by the context's customizers. */
  EventReceiver receiver(SagaRuntime started) {
    EventReceiver decorated = receiver;
    if (decorated == null) {
      decorated = started;
      for (EventReceiverCustomizer customizer : customizers.orderedStream().toList()) {
        decorated = customizer.customize(decorated);
      }
      receiver = decorated;
    }
    return decorated;
  }

  private SagaRuntime startedRuntime() {
    SagaRuntime available = runtime.getIfUnique();
    return available != null && available.isStarted() ? available : null;
  }
}
