package io.github.gkosharovdev.sagaforge.spring.events;

import io.github.gkosharovdev.sagaforge.core.spi.Outbox;
import io.github.gkosharovdev.sagaforge.core.spi.OutgoingMessages;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Publishes every domain event recorded in a unit of work through Spring's {@link
 * ApplicationEventPublisher}, inside the unit of work's transaction ({@code
 * specs/008-spring-boot-starter} FR-018a, contracts/application-events.md). Decorates the
 * transport's {@link Outbox}: same timing, same command support.
 *
 * <p>Spring's semantics then apply. {@code @TransactionalEventListener}s and Spring Modulith's
 * {@code @ApplicationModuleListener}s run after the commit and never on a rollback; Spring
 * Modulith's registry stores a publication per such listener in the same transaction. A plain
 * {@code @EventListener} runs synchronously inside the unit of work, and its failure rolls the unit
 * of work back.
 *
 * <p>Since {@code specs/014-publish-once} (contracts/inbound-route.md PO1) it publishes under the
 * {@code PublishingGuard}, so {@link InboundSagaEventListener} does not take these events back in,
 * and skips the events Spring already delivered before {@link InboundSagaEventListener} recorded
 * them into the unit of work.
 */
public final class ApplicationEventPublishingOutbox implements Outbox {

  private final Outbox delegate;
  private final ApplicationEventPublisher publisher;

  public ApplicationEventPublishingOutbox(Outbox delegate, ApplicationEventPublisher publisher) {
    this.delegate = delegate;
    this.publisher = publisher;
  }

  /**
   * @return the decorated outbox
   */
  public Outbox delegate() {
    return delegate;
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
  public boolean observesRecordedEvents() {
    return true;
  }

  @Override
  public void store(OutgoingMessages batch) {
    if (!batch.events().isEmpty()
        || !batch.commands().isEmpty()
        || !batch.scheduled().isEmpty()
        || delegate.observesRecordedEvents()) {
      delegate.store(batch);
    }
    try {
      PublishingGuard.run(
          () ->
              batch.recordedEvents().stream()
                  .filter(event -> !AlreadyPublishedEvents.contains(event))
                  .forEach(publisher::publishEvent));
    } finally {
      AlreadyPublishedEvents.clear();
    }
  }

  @Override
  public void committed(OutgoingMessages batch) {
    delegate.committed(batch);
  }

  /**
   * Scheduling is the delegate's: deadlines and scheduled commands are stored by it, not by this
   * wrapper (017).
   */
  @Override
  public boolean supportsScheduling() {
    return delegate.supportsScheduling();
  }

  @Override
  public java.util.Set<String> cancel(java.util.Collection<String> messageIds) {
    return delegate.cancel(messageIds);
  }

  /** Forwards to the delegate ({@code specs/021-sender-command-identity}). */
  @Override
  public boolean reschedule(String messageId, java.time.Instant at) {
    return delegate.reschedule(messageId, at);
  }
}
