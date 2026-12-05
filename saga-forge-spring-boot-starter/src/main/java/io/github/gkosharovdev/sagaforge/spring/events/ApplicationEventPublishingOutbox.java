package io.github.gkosharovdev.sagaforge.spring.events;

import io.github.gkosharovdev.sagaforge.core.spi.EventDispatcher;
import io.github.gkosharovdev.sagaforge.core.spi.Outbox;
import io.github.gkosharovdev.sagaforge.core.spi.OutgoingMessages;
import io.github.gkosharovdev.sagaforge.spring.SagaForgeConfigurationException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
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
   * Wraps {@code outbox} so that its recorded events are published to Spring, keeping the bean's
   * other role ({@code specs/022-outbox-failure-policy} contracts/starter-integration.md S5): an
   * outbox registered also as the {@link EventDispatcher} stays the dispatcher; any other Saga
   * Forge SPI the bean is registered as is refused, since a wrapper cannot keep it. The roles come
   * from {@code registeredType}, the type the bean is declared with (a {@code @Bean} method's
   * return type, a component's class), not from the object's class: a bean declared as {@code
   * Outbox} stays an outbox only, whatever else its object implements.
   *
   * @param beanName the bean's name, for the error message
   * @param registeredType the type the bean is registered with
   * @return an {@code ApplicationEventPublishingOutbox}, or a wrapper that is an {@code Outbox} and
   *     an {@code EventDispatcher} delegating {@code dispatch} to {@code outbox}
   * @throws SagaForgeConfigurationException if {@code registeredType} is another {@code core.spi}
   *     interface too
   */
  public static Outbox wrap(
      Outbox outbox,
      ApplicationEventPublisher publisher,
      String beanName,
      Class<?> registeredType) {
    List<Class<?>> others = otherSpiInterfaces(registeredType);
    if (!others.isEmpty()) {
      String names = others.stream().map(Class::getSimpleName).collect(Collectors.joining(", "));
      throw new SagaForgeConfigurationException(
          "Bean '" + beanName + "' implements Outbox and " + names + ".",
          "Register the outbox as a bean of its own; saga-forge.application-events.mode="
              + "in-transaction wraps it, and a wrapper cannot keep "
              + names
              + ".");
    }
    ApplicationEventPublishingOutbox publishing =
        new ApplicationEventPublishingOutbox(outbox, publisher);
    return outbox instanceof EventDispatcher dispatcher
            && EventDispatcher.class.isAssignableFrom(registeredType)
        ? new DispatchingOutbox(publishing, dispatcher)
        : publishing;
  }

  /** {@link #wrap(Outbox, ApplicationEventPublisher, String, Class)} by the object's own class. */
  public static Outbox wrap(Outbox outbox, ApplicationEventPublisher publisher, String beanName) {
    return wrap(outbox, publisher, beanName, outbox.getClass());
  }

  /** {@link #wrap(Outbox, ApplicationEventPublisher, String)} for an unnamed outbox. */
  public static Outbox wrap(Outbox outbox, ApplicationEventPublisher publisher) {
    return wrap(outbox, publisher, outbox.getClass().getName());
  }

  /** The {@code core.spi} interfaces of {@code type} other than {@code Outbox}/dispatcher. */
  private static List<Class<?>> otherSpiInterfaces(Class<?> type) {
    Set<Class<?>> interfaces = new LinkedHashSet<>();
    for (Class<?> current = type; current != null; current = current.getSuperclass()) {
      collect(current, interfaces);
    }
    return interfaces.stream()
        .filter(candidate -> candidate.getPackageName().startsWith(SPI_PACKAGE))
        .filter(candidate -> candidate != Outbox.class && candidate != EventDispatcher.class)
        .filter(candidate -> !candidate.isAssignableFrom(Outbox.class))
        .filter(candidate -> !candidate.isAssignableFrom(EventDispatcher.class))
        .toList();
  }

  private static void collect(Class<?> type, Set<Class<?>> into) {
    for (Class<?> declared : type.getInterfaces()) {
      if (into.add(declared)) {
        collect(declared, into);
      }
    }
  }

  private static final String SPI_PACKAGE = "io.github.gkosharovdev.sagaforge.core.spi";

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

  /**
   * An outbox that was also the event dispatcher, wrapped: the outbox side publishes to Spring, the
   * dispatcher side delegates to the bean (022 S5, closes G-020-10).
   */
  static final class DispatchingOutbox implements Outbox, EventDispatcher {

    private final ApplicationEventPublishingOutbox outbox;
    private final EventDispatcher dispatcher;

    DispatchingOutbox(ApplicationEventPublishingOutbox outbox, EventDispatcher dispatcher) {
      this.outbox = outbox;
      this.dispatcher = dispatcher;
    }

    /**
     * @return the publishing outbox
     */
    ApplicationEventPublishingOutbox publishing() {
      return outbox;
    }

    @Override
    public void dispatch(Object domainEvent) {
      dispatcher.dispatch(domainEvent);
    }

    @Override
    public void registerSagaType(Class<?> sagaClass) {
      dispatcher.registerSagaType(sagaClass);
    }

    @Override
    public Timing timing() {
      return outbox.timing();
    }

    @Override
    public boolean supportsCommands() {
      return outbox.supportsCommands();
    }

    @Override
    public boolean observesRecordedEvents() {
      return outbox.observesRecordedEvents();
    }

    @Override
    public void store(OutgoingMessages batch) {
      outbox.store(batch);
    }

    @Override
    public void committed(OutgoingMessages batch) {
      outbox.committed(batch);
    }

    @Override
    public boolean supportsScheduling() {
      return outbox.supportsScheduling();
    }

    @Override
    public java.util.Set<String> cancel(java.util.Collection<String> messageIds) {
      return outbox.cancel(messageIds);
    }

    @Override
    public boolean reschedule(String messageId, java.time.Instant at) {
      return outbox.reschedule(messageId, at);
    }
  }
}
