package io.github.gkosharovdev.sagaforge.spring.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.event.EventPublisher;
import io.github.gkosharovdev.sagaforge.core.spi.EventDispatcher;
import io.github.gkosharovdev.sagaforge.core.spi.Outbox;
import io.github.gkosharovdev.sagaforge.core.spi.OutgoingMessages;
import io.github.gkosharovdev.sagaforge.core.spi.SagaContextStore;
import io.github.gkosharovdev.sagaforge.core.spi.StorageProvider;
import io.github.gkosharovdev.sagaforge.core.spi.TransactionBoundary;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStore;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.runtime.support.CapturingOutbox;
import io.github.gkosharovdev.sagaforge.runtime.support.ConcurrentSagaContextStore;
import io.github.gkosharovdev.sagaforge.runtime.support.InMemoryTransactionBoundary;
import io.github.gkosharovdev.sagaforge.runtime.support.TestTransport;
import io.github.gkosharovdev.sagaforge.runtime.support.TransactionalInMemoryStorageProvider;
import io.github.gkosharovdev.sagaforge.spring.SagaForgeConfigurationException;
import io.github.gkosharovdev.sagaforge.spring.events.ApplicationEventsModeTest.Completer;
import io.github.gkosharovdev.sagaforge.spring.events.ApplicationEventsModeTest.Listener;
import io.github.gkosharovdev.sagaforge.spring.events.ApplicationEventsModeTest.ShortSaga;
import io.github.gkosharovdev.sagaforge.spring.fixtures.order.OrderEvents.OrderCompletedEvent;
import io.github.gkosharovdev.sagaforge.spring.fixtures.order.OrderEvents.OrderCreatedEvent;
import io.github.gkosharovdev.sagaforge.spring.runtime.SagaModelContributor;
import io.github.gkosharovdev.sagaforge.spring.support.StarterRunner;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationEventPublisher;

/**
 * {@code ApplicationEventPublishingOutbox.wrap} keeps a bean's dispatcher role ({@code
 * specs/022-outbox-failure-policy} contracts/starter-integration.md S5, tasks.md T059; closes
 * G-020-10).
 */
class ApplicationEventPublishingOutboxWrapTest {

  /** An outbox that is the event dispatcher too, as a loop-back test transport is. */
  static final class DispatchingTransport implements Outbox, EventDispatcher {

    final CapturingOutbox outbox;
    final TestTransport transport = new TestTransport();

    DispatchingTransport(InMemoryTransactionBoundary boundary) {
      this.outbox = CapturingOutbox.inTransaction(boundary);
    }

    @Override
    public void dispatch(Object domainEvent) {
      transport.dispatch(domainEvent);
    }

    @Override
    public void registerSagaType(Class<?> sagaClass) {
      transport.registerSagaType(sagaClass);
    }

    @Override
    public Timing timing() {
      return outbox.timing();
    }

    @Override
    public void store(OutgoingMessages batch) {
      outbox.store(batch);
    }

    @Override
    public void committed(OutgoingMessages batch) {
      outbox.committed(batch);
    }
  }

  /** An outbox that is a message store too: a wrapper cannot keep that role. */
  private static Outbox outboxAndStore() {
    return (Outbox)
        Proxy.newProxyInstance(
            ApplicationEventPublishingOutboxWrapTest.class.getClassLoader(),
            new Class<?>[] {Outbox.class, MessageStore.class},
            (proxy, method, args) -> {
              throw new UnsupportedOperationException(method.getName());
            });
  }

  private static final ApplicationEventPublisher NO_PUBLISHER = event -> {};

  @Test
  @DisplayName("an outbox only: the publishing outbox, unchanged")
  void outboxOnly() {
    Outbox outbox = CapturingOutbox.inTransaction(new InMemoryTransactionBoundary());

    assertThat(ApplicationEventPublishingOutbox.wrap(outbox, NO_PUBLISHER, "outbox"))
        .isInstanceOf(ApplicationEventPublishingOutbox.class)
        .isNotInstanceOf(EventDispatcher.class)
        .satisfies(
            wrapped ->
                assertThat(((ApplicationEventPublishingOutbox) wrapped).delegate())
                    .isSameAs(outbox));
  }

  @Test
  @DisplayName("an outbox and a dispatcher: the wrapper stays an EventDispatcher and delegates")
  void outboxAndDispatcher() {
    DispatchingTransport bean = new DispatchingTransport(new InMemoryTransactionBoundary());

    Outbox wrapped = ApplicationEventPublishingOutbox.wrap(bean, NO_PUBLISHER, "transport");

    assertThat(wrapped).isInstanceOf(EventDispatcher.class);
    ((EventDispatcher) wrapped).dispatch("an event");
    ((EventDispatcher) wrapped).registerSagaType(ShortSaga.class);
    assertThat(bean.transport.dispatched()).containsExactly("an event");
    assertThat(bean.transport.registeredSagaTypes()).containsExactly(ShortSaga.class);
    assertThat(wrapped.timing()).isEqualTo(Outbox.Timing.IN_TRANSACTION);
  }

  @Test
  @DisplayName(
      "a dual-role object registered as an Outbox only: wrapped as an outbox, no second dispatcher")
  void registeredAsOutboxOnly() {
    DispatchingTransport bean = new DispatchingTransport(new InMemoryTransactionBoundary());

    assertThat(ApplicationEventPublishingOutbox.wrap(bean, NO_PUBLISHER, "outbox", Outbox.class))
        .isInstanceOf(ApplicationEventPublishingOutbox.class)
        .isNotInstanceOf(EventDispatcher.class);
    assertThat(
            ApplicationEventPublishingOutbox.wrap(
                outboxAndStore(), NO_PUBLISHER, "log", Outbox.class))
        .isInstanceOf(ApplicationEventPublishingOutbox.class);
  }

  @Test
  @DisplayName("an outbox and a message store: refused, naming the bean and the two-bean rule")
  void outboxAndOtherSpi() {
    assertThatThrownBy(
            () -> ApplicationEventPublishingOutbox.wrap(outboxAndStore(), NO_PUBLISHER, "log"))
        .isInstanceOf(SagaForgeConfigurationException.class)
        .hasMessageContaining("Bean 'log' implements Outbox and MessageStore")
        .hasMessageContaining("bean of its own");
  }

  @Test
  @DisplayName(
      "one bean as outbox and dispatcher: the runtime assembles, delivers and publishes events")
  void runtimeAssembles() {
    InMemoryTransactionBoundary boundary = new InMemoryTransactionBoundary();
    DispatchingTransport bean = new DispatchingTransport(boundary);
    ApplicationContextRunner runner =
        StarterRunner.runner()
            .withConfiguration(AutoConfigurations.of(ApplicationEventsConfiguration.class))
            .withBean(TransactionBoundary.class, () -> boundary)
            .withBean(
                StorageProvider.class, () -> new TransactionalInMemoryStorageProvider(boundary))
            .withBean(SagaContextStore.class, ConcurrentSagaContextStore::new)
            .withBean(DispatchingTransport.class, () -> bean)
            .withBean(
                SagaModelContributor.class, () -> () -> List.of(ShortSaga.class, Completer.class))
            .withBean(Completer.class, Completer::new)
            .withBean(Listener.class, Listener::new);

    runner.run(
        context -> {
          assertThat(context).hasNotFailed();
          assertThat(context.getBean(EventDispatcher.class))
              .isSameAs(context.getBean(Outbox.class))
              .isInstanceOf(ApplicationEventPublishingOutbox.DispatchingOutbox.class);
          bean.transport.connect(context.getBean(SagaRuntime.class)).loopBack();

          context
              .getBean(EventPublisher.class)
              .publish(new OrderCreatedEvent("o-1", BigDecimal.ONE));

          assertThat(context.getBean(Listener.class).events)
              .containsExactly(new OrderCompletedEvent("o-1"));
          assertThat(
                  context
                      .getBean(StorageProvider.class)
                      .findByAssociation("orderId", "o-1")
                      .stream()
                      .map(instance -> instance.status().name()))
              .containsExactly("COMPLETED");
        });
  }
}
