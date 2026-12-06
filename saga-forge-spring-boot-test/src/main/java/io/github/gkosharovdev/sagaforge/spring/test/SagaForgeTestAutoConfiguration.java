package io.github.gkosharovdev.sagaforge.spring.test;

import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifiers;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperations;
import io.github.gkosharovdev.sagaforge.core.spi.EventDispatcher;
import io.github.gkosharovdev.sagaforge.core.spi.MetadataAccessor;
import io.github.gkosharovdev.sagaforge.core.spi.Outbox;
import io.github.gkosharovdev.sagaforge.core.spi.SagaContextStore;
import io.github.gkosharovdev.sagaforge.core.spi.StorageProvider;
import io.github.gkosharovdev.sagaforge.core.spi.TransactionBoundary;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.spring.events.ApplicationEventsConfiguration;
import io.github.gkosharovdev.sagaforge.spring.host.SpringHostConfiguration;
import io.github.gkosharovdev.sagaforge.spring.runtime.SagaRuntimeConfiguration;
import io.github.gkosharovdev.sagaforge.spring.runtime.SagaRuntimeCustomizer;
import io.github.gkosharovdev.sagaforge.spring.runtime.SagaRuntimeLifecycle;
import io.github.gkosharovdev.sagaforge.spring.transport.EventReceiverCustomizer;
import io.github.gkosharovdev.sagaforge.spring.transport.TransportProperties;
import io.github.gkosharovdev.sagaforge.test.FixtureClock;
import io.github.gkosharovdev.sagaforge.test.InMemorySagaInfrastructure;
import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Primary;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Assembles the Saga Forge test mode when its marker bean is present ({@code
 * specs/020-spring-context-tests} contracts/spring-test-mode.md): in-memory storage and {@code
 * SagaContext} values, a loop-back transport that delivers synchronously once the application's
 * transaction commits, a transaction boundary over the context's transaction manager (an in-memory
 * one when the application has none), the infrastructure's clock as the primary {@link Clock}, and
 * a {@link SagaFixture} over the context's runtime. The starter assembles the runtime itself, as in
 * production.
 */
@AutoConfiguration(
    before = {
      SagaRuntimeConfiguration.class,
      ApplicationEventsConfiguration.class,
      SpringHostConfiguration.class
    },
    beforeName = {
      "io.github.gkosharovdev.sagaforge.spring.SpringTransactionConfiguration",
      "io.github.gkosharovdev.sagaforge.spring.storage.PostgresStorageConfiguration",
      "io.github.gkosharovdev.sagaforge.spring.modulith.ModulithInteropConfiguration",
      "io.github.gkosharovdev.sagaforge.spring.transport.InMemoryTransportConfiguration",
      // @EnableTransactionManagement there needs a transaction manager to exist already
      "org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration"
    },
    afterName = {
      // the application's own transaction manager wins over the in-memory one
      "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration",
      "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
      "org.springframework.boot.transaction.jta.autoconfigure.JtaAutoConfiguration"
    })
@ConditionalOnBean(name = SagaForgeTestMode.BEAN_NAME)
@ConditionalOnProperty(
    prefix = "saga-forge",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
public class SagaForgeTestAutoConfiguration {

  static final String STORAGE = "sagaForgeTestStorage";
  static final String CONTEXT_STORE = "sagaForgeTestContextStore";
  static final String DISPATCHER = "sagaForgeTestEventDispatcher";
  static final String OUTBOX = "sagaForgeTestOutbox";

  private static final System.Logger LOG =
      System.getLogger("io.github.gkosharovdev.sagaforge.spring.test");

  @Bean
  static TestModeBeanCheck sagaForgeTestModeBeanCheck() {
    return new TestModeBeanCheck();
  }

  @Bean
  InMemorySagaInfrastructure sagaForgeTestInfrastructure(
      Environment environment,
      ObjectProvider<MetadataAccessor> metadataAccessor,
      ObjectProvider<FailureClassifiers> failureClassifiers,
      ObjectProvider<DomainTypes> domainTypes) {
    int attempts =
        Binder.get(environment)
            .bind("saga-forge.transport", TransportProperties.class)
            .orElseGet(TransportProperties::new)
            .getMaxAttempts();
    return InMemorySagaInfrastructure.builder()
        .checkContextValues(true)
        .outboxCommandAttempts(attempts)
        .metadataAccessor(metadataAccessor.getIfAvailable(() -> MetadataAccessor.NONE))
        // 022: the application's composition, so a test classifies as production; the runtime
        // customizer hands the same instance to the runtime.
        .failureClassifiers(failureClassifiers.getIfAvailable(FailureClassifiers::none))
        .domainTypes(domainTypes.getIfAvailable(DomainTypes::builtIn))
        .build();
  }

  @Bean(STORAGE)
  StorageProvider sagaForgeTestStorage(InMemorySagaInfrastructure infrastructure) {
    return infrastructure.storage();
  }

  @Bean(CONTEXT_STORE)
  SagaContextStore sagaForgeTestContextStore(InMemorySagaInfrastructure infrastructure) {
    return infrastructure.contextStore();
  }

  @Bean
  SynchronousDelivery sagaForgeTestDelivery(
      InMemorySagaInfrastructure infrastructure,
      ObjectProvider<SagaRuntime> runtime,
      ObjectProvider<EventReceiverCustomizer> customizers) {
    return new SynchronousDelivery(infrastructure, runtime, customizers);
  }

  @Bean(DISPATCHER)
  EventDispatcher sagaForgeTestEventDispatcher(
      InMemorySagaInfrastructure infrastructure, SynchronousDelivery delivery) {
    return new TransactionAwareEventDispatcher(
        infrastructure.dispatcher(), delivery, new TransactionPhase(infrastructure));
  }

  @Bean(OUTBOX)
  Outbox sagaForgeTestOutbox(
      InMemorySagaInfrastructure infrastructure, SynchronousDelivery delivery) {
    return new TransactionAwareOutbox(
        infrastructure.outbox(), delivery, new TransactionPhase(infrastructure));
  }

  @Bean
  @ConditionalOnMissingBean(PlatformTransactionManager.class)
  PlatformTransactionManager sagaForgeTestTransactionManager() {
    return new InMemoryTransactionManager();
  }

  @Bean
  TransactionBoundary sagaForgeTestTransactionBoundary(
      ObjectProvider<PlatformTransactionManager> transactionManager,
      InMemorySagaInfrastructure infrastructure) {
    return new TestTransactionBoundary(transactionManager.getObject(), infrastructure);
  }

  @Bean
  @Primary
  Clock sagaForgeTestClock(InMemorySagaInfrastructure infrastructure) {
    return infrastructure.clock();
  }

  @Bean
  @Order(Ordered.LOWEST_PRECEDENCE)
  SagaRuntimeCustomizer sagaForgeTestRuntimeCustomizer(InMemorySagaInfrastructure infrastructure) {
    return infrastructure::customize;
  }

  @Bean
  @Lazy
  SagaFixture sagaForgeTestFixture(
      InMemorySagaInfrastructure infrastructure,
      SagaRuntime runtime,
      SynchronousDelivery delivery) {
    return infrastructure.fixture(runtime, delivery.receiver(runtime));
  }

  /**
   * The attached fixture's operator actions on given-up commands ({@code
   * specs/023-message-operations}), so the {@code sagamessages} endpoint answers in test mode too.
   */
  @Bean
  @Lazy
  @ConditionalOnMissingBean(MessageOperations.class)
  MessageOperations sagaForgeTestMessageOperations(SagaFixture sagaForgeTestFixture) {
    return sagaForgeTestFixture.messages();
  }

  @Bean
  SmartLifecycle sagaForgeTestDeliveryLifecycle(
      SynchronousDelivery delivery,
      InMemorySagaInfrastructure infrastructure,
      ObjectProvider<PlatformTransactionManager> transactionManager) {
    return new StartupDelivery(delivery, infrastructure, transactionManager);
  }

  /** Logs the test mode once the runtime has started, then delivers what waited for it. */
  private static final class StartupDelivery implements SmartLifecycle {

    private final SynchronousDelivery delivery;
    private final InMemorySagaInfrastructure infrastructure;
    private final ObjectProvider<PlatformTransactionManager> transactionManager;
    private volatile boolean running;

    private StartupDelivery(
        SynchronousDelivery delivery,
        InMemorySagaInfrastructure infrastructure,
        ObjectProvider<PlatformTransactionManager> transactionManager) {
      this.delivery = delivery;
      this.infrastructure = infrastructure;
      this.transactionManager = transactionManager;
    }

    @Override
    public void start() {
      boolean inMemory = transactionManager.getIfUnique() instanceof InMemoryTransactionManager;
      FixtureClock clock = infrastructure.clock();
      LOG.log(
          System.Logger.Level.INFO,
          "saga.testMode storage=in-memory delivery=synchronous transactions="
              + (inMemory ? "in-memory" : "application")
              + " clock="
              + clock.instant());
      running = true;
      delivery.deliver();
    }

    @Override
    public void stop() {
      running = false;
    }

    @Override
    public boolean isRunning() {
      return running;
    }

    @Override
    public int getPhase() {
      return SagaRuntimeLifecycle.PHASE + 1;
    }
  }
}
