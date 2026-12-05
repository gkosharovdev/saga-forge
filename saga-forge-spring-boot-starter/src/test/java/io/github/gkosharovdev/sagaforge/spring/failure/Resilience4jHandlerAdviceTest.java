package io.github.gkosharovdev.sagaforge.spring.failure;

import static io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness.await;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.event.DomainEvents;
import io.github.gkosharovdev.sagaforge.core.spi.SagaContextStore;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.core.spi.StorageProvider;
import io.github.gkosharovdev.sagaforge.core.spi.TransactionBoundary;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStore;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.runtime.support.ConcurrentSagaContextStore;
import io.github.gkosharovdev.sagaforge.runtime.support.InMemoryTransactionBoundary;
import io.github.gkosharovdev.sagaforge.runtime.support.TransactionalInMemoryStorageProvider;
import io.github.gkosharovdev.sagaforge.spring.runtime.SagaModelContributor;
import io.github.gkosharovdev.sagaforge.spring.support.StarterRunner;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.BillingSaga;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.CardCharged;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.ChargeCard;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.InvoiceIssued;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.InMemoryMessageStore;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.spring6.circuitbreaker.configure.CircuitBreakerConfiguration;
import io.github.resilience4j.spring6.circuitbreaker.configure.CircuitBreakerConfigurationProperties;
import io.github.resilience4j.spring6.fallback.configure.FallbackConfiguration;
import io.github.resilience4j.spring6.spelresolver.configure.SpelResolverConfiguration;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.context.annotation.Import;

/**
 * Resilience4j's {@code @CircuitBreaker} advice on a class-proxied {@code @CommandHandler} bean
 * (specs/022-outbox-failure-policy US4 scenarios 1, 2, 4; SC-005; research R8, T002: the aspect is
 * registered by hand): it runs once per handling, and while the breaker is open the relay retries
 * by its budget instead of compensating at once.
 */
class Resilience4jHandlerAdviceTest {

  private static final Duration WAIT = Duration.ofSeconds(10);
  private static final int MAX_ATTEMPTS = 3;

  /** The handler of {@link ChargeCard}, guarded by a breaker. */
  public static class CardGateway {

    private final AtomicInteger calls = new AtomicInteger();

    /** Through a method: a class proxy's own fields are never initialised. */
    public int calls() {
      return calls.get();
    }

    @CircuitBreaker(name = "cards")
    @CommandHandler
    public void charge(ChargeCard command) {
      calls.incrementAndGet();
      DomainEvents.record(new CardCharged(command.invoiceId()));
    }
  }

  @Configuration(proxyBeanMethods = false)
  @EnableAspectJAutoProxy(proxyTargetClass = true)
  @Import({
    CircuitBreakerConfiguration.class,
    FallbackConfiguration.class,
    SpelResolverConfiguration.class
  })
  static class Breakers {

    @Bean
    CircuitBreakerConfigurationProperties circuitBreakerProperties() {
      return new CircuitBreakerConfigurationProperties();
    }

    @Bean
    CardGateway cardGateway() {
      return new CardGateway();
    }
  }

  private final ApplicationContextRunner runner;

  Resilience4jHandlerAdviceTest() {
    InMemoryTransactionBoundary boundary = new InMemoryTransactionBoundary();
    runner =
        StarterRunner.runner()
            .withUserConfiguration(Breakers.class)
            .withBean(TransactionBoundary.class, () -> boundary)
            .withBean(
                StorageProvider.class, () -> new TransactionalInMemoryStorageProvider(boundary))
            .withBean(SagaContextStore.class, ConcurrentSagaContextStore::new)
            .withBean(MessageStore.class, InMemoryMessageStore::new)
            .withBean(
                SagaModelContributor.class,
                () -> () -> List.of(BillingSaga.class, CardGateway.class))
            .withPropertyValues(
                "saga-forge.transport.max-attempts=" + MAX_ATTEMPTS,
                "saga-forge.transport.initial-backoff=50ms",
                "saga-forge.transport.max-backoff=100ms",
                "saga-forge.transport.poll-interval=20ms",
                "saga-forge.transport.leadership.lease-duration=600ms",
                "saga-forge.transport.leadership.renew-interval=200ms",
                "saga-forge.transport.leadership.check-interval=50ms",
                "saga-forge.recovery.enabled=false");
  }

  private static StoredMessage charge(AssertableApplicationContext context) {
    return ((InMemoryMessageStore) context.getBean(MessageStore.class))
        .all().stream()
            .filter(m -> m.payloadType().equals(ChargeCard.class.getName()))
            .findFirst()
            .orElse(null);
  }

  private static SagaStatus status(AssertableApplicationContext context, String sagaId) {
    return context.getBean(StorageProvider.class).findById(sagaId).orElseThrow().status();
  }

  @Test
  @DisplayName("US4 1: the handler bean is a class proxy and the breaker's advice runs once")
  void adviceRunsOnce() {
    runner.run(
        context -> {
          assertThat(context).hasNotFailed();
          CardGateway gateway = context.getBean(CardGateway.class);
          assertThat(gateway.getClass().getName()).contains("$$");
          CircuitBreakerRegistry registry = context.getBean(CircuitBreakerRegistry.class);

          String sagaId =
              context
                  .getBean(SagaRuntime.class)
                  .receive(new InvoiceIssued("i-1"))
                  .results()
                  .get(0)
                  .sagaId();

          await(
              () -> status(context, sagaId) == SagaStatus.COMPLETED, WAIT, "the saga to complete");
          assertThat(gateway.calls()).isEqualTo(1);
          assertThat(registry.circuitBreaker("cards").getMetrics().getNumberOfSuccessfulCalls())
              .isEqualTo(1);
        });
  }

  @Test
  @DisplayName(
      "US4 2, 4, SC-005: an open breaker is retried by the budget, then the saga compensates")
  void openBreakerRetried() {
    runner.run(
        context -> {
          assertThat(context).hasNotFailed();
          CardGateway gateway = context.getBean(CardGateway.class);
          context
              .getBean(CircuitBreakerRegistry.class)
              .circuitBreaker("cards")
              .transitionToForcedOpenState();

          String sagaId =
              context
                  .getBean(SagaRuntime.class)
                  .receive(new InvoiceIssued("i-1"))
                  .results()
                  .get(0)
                  .sagaId();

          await(
              () -> charge(context) != null && charge(context).attempts() == 1,
              WAIT,
              "the first failed attempt");
          StoredMessage afterFirst = charge(context);
          assertThat(afterFirst.status()).isEqualTo(MessageStatus.UNCONSUMED);
          assertThat(afterFirst.nextAttemptAt()).isNotNull();
          assertThat(status(context, sagaId)).isEqualTo(SagaStatus.RUNNING);

          await(
              () -> status(context, sagaId) == SagaStatus.COMPENSATED,
              WAIT,
              "the saga to compensate once the budget is spent");
          assertThat(charge(context).attempts()).isEqualTo(MAX_ATTEMPTS);
          assertThat(charge(context).status()).isEqualTo(MessageStatus.SET_ASIDE);
          assertThat(gateway.calls()).isZero();
        });
  }
}
