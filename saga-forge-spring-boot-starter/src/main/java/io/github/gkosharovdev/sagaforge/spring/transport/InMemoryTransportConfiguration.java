package io.github.gkosharovdev.sagaforge.spring.transport;

import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifiers;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperations;
import io.github.gkosharovdev.sagaforge.core.spi.EventDispatcher;
import io.github.gkosharovdev.sagaforge.core.spi.MetadataAccessor;
import io.github.gkosharovdev.sagaforge.core.spi.Outbox;
import io.github.gkosharovdev.sagaforge.core.spi.TransactionBoundary;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStore;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.spring.SpringTransactionConfiguration;
import io.github.gkosharovdev.sagaforge.spring.failure.SagaForgeFailureConfiguration;
import io.github.gkosharovdev.sagaforge.spring.runtime.SagaForgeDomainTypesConfiguration;
import io.github.gkosharovdev.sagaforge.spring.storage.PostgresStorageConfiguration;
import io.github.gkosharovdev.sagaforge.spring.telemetry.SagaForgeTelemetry;
import io.github.gkosharovdev.sagaforge.transport.inmemory.InMemoryTransport;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * The in-memory transport (007), the default when no broker transport is on the class path ({@code
 * specs/008-spring-boot-starter} FR-008): a managed executor, the transport over the {@link
 * MessageStore}, its {@link EventDispatcher} and {@link Outbox} as beans for the runtime, and the
 * {@link TransportLifecycle} that starts it around the started runtime and stops it first.
 */
@AutoConfiguration(
    after = {
      SagaForgeDomainTypesConfiguration.class,
      SagaForgeFailureConfiguration.class,
      SpringTransactionConfiguration.class,
      PostgresStorageConfiguration.class
    })
@ConditionalOnProperty(
    prefix = "saga-forge",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
@ConditionalOnClass(InMemoryTransport.class)
@ConditionalOnBean({MessageStore.class, TransactionBoundary.class})
@EnableConfigurationProperties(TransportProperties.class)
public class InMemoryTransportConfiguration {

  @Bean(name = "sagaForgeTransportExecutor")
  @ConditionalOnMissingBean(name = "sagaForgeTransportExecutor")
  public ThreadPoolTaskExecutor sagaForgeTransportExecutor(TransportProperties properties) {
    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(properties.getWorkers());
    executor.setMaxPoolSize(properties.getWorkers());
    executor.setThreadNamePrefix("saga-forge-transport-");
    executor.setWaitForTasksToCompleteOnShutdown(true);
    return executor;
  }

  @Bean
  @ConditionalOnMissingBean
  public InMemoryTransport sagaForgeInMemoryTransport(
      MessageStore messageStore,
      TransactionBoundary transactions,
      TransportProperties properties,
      ThreadPoolTaskExecutor sagaForgeTransportExecutor,
      ObjectProvider<SagaForgeTelemetry> telemetry,
      ObjectProvider<Clock> clock,
      ObjectProvider<DomainTypes> domainTypes,
      ObjectProvider<MetadataAccessor> metadataAccessor,
      ObjectProvider<FailureClassifiers> failureClassifiers) {
    SagaForgeTelemetry resolved = telemetry.getIfAvailable(SagaForgeTelemetry::none);
    return InMemoryTransport.builder()
        .messageStore(messageStore)
        .transactions(transactions)
        .settings(properties.toSettings())
        .executor(sagaForgeTransportExecutor)
        .clock(clock.getIfUnique(Clock::systemUTC))
        .openTelemetry(resolved.openTelemetry())
        .telemetry(resolved.settings())
        .domainTypes(domainTypes.getIfAvailable(DomainTypes::builtIn))
        .metadataAccessor(metadataAccessor.getIfAvailable(() -> MetadataAccessor.NONE))
        .failureClassifiers(failureClassifiers.getIfAvailable(FailureClassifiers::none))
        .build();
  }

  /**
   * The transport's operator API for its messages ({@code specs/023-message-operations}): list,
   * redeliver and discard set-aside messages. Under Spring Modulith interop the registry takes no
   * operator writes: they answer {@code NOT_SUPPORTED}, and the {@code sagamessages} endpoint 503.
   */
  @Bean
  @ConditionalOnMissingBean(MessageOperations.class)
  public MessageOperations sagaForgeMessageOperations(InMemoryTransport transport) {
    return transport.queries();
  }

  @Bean
  @ConditionalOnMissingBean(EventDispatcher.class)
  public EventDispatcher sagaForgeEventDispatcher(InMemoryTransport transport) {
    return transport.dispatcher();
  }

  @Bean
  @ConditionalOnMissingBean(Outbox.class)
  public Outbox sagaForgeOutbox(InMemoryTransport transport) {
    return transport.outbox();
  }

  @Bean
  @ConditionalOnMissingBean
  public TransportLifecycle sagaForgeTransportLifecycle(
      InMemoryTransport transport,
      ObjectProvider<SagaRuntime> runtimes,
      ObjectProvider<EventReceiverCustomizer> customizers,
      Environment environment) {
    Duration timeout =
        environment.getProperty(
            "spring.lifecycle.timeout-per-shutdown-phase", Duration.class, Duration.ofSeconds(30));
    return new TransportLifecycle(transport, runtimes, customizers, timeout);
  }
}
