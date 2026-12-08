package io.github.gkosharovdev.sagaforge.spring.runtime;

import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.event.EventPublisher;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifiers;
import io.github.gkosharovdev.sagaforge.core.spi.AggregateEventSource;
import io.github.gkosharovdev.sagaforge.core.spi.AggregateResolver;
import io.github.gkosharovdev.sagaforge.core.spi.EventDispatcher;
import io.github.gkosharovdev.sagaforge.core.spi.HandlerInstanceProvider;
import io.github.gkosharovdev.sagaforge.core.spi.HandlerParameterResolver;
import io.github.gkosharovdev.sagaforge.core.spi.MetadataAccessor;
import io.github.gkosharovdev.sagaforge.core.spi.Outbox;
import io.github.gkosharovdev.sagaforge.core.spi.SagaContextStore;
import io.github.gkosharovdev.sagaforge.core.spi.SagaObjectProvider;
import io.github.gkosharovdev.sagaforge.core.spi.StorageProvider;
import io.github.gkosharovdev.sagaforge.core.spi.TransactionBoundary;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.core.spi.model.MessageTypes;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.spring.SagaForgeConfigurationException;
import io.github.gkosharovdev.sagaforge.spring.SagaForgeProperties;
import io.github.gkosharovdev.sagaforge.spring.SpringTransactionConfiguration;
import io.github.gkosharovdev.sagaforge.spring.failure.SagaForgeFailureConfiguration;
import io.github.gkosharovdev.sagaforge.spring.host.SpringHandlerInstanceProvider;
import io.github.gkosharovdev.sagaforge.spring.host.SpringHostConfiguration;
import io.github.gkosharovdev.sagaforge.spring.storage.PostgresStorageConfiguration;
import io.github.gkosharovdev.sagaforge.spring.telemetry.SagaForgeTelemetry;
import io.github.gkosharovdev.sagaforge.spring.telemetry.SagaForgeTelemetryConfiguration;
import io.github.gkosharovdev.sagaforge.spring.transport.InMemoryTransportConfiguration;
import io.github.gkosharovdev.sagaforge.spring.transport.TransportProperties;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * Assembles the application's {@link SagaRuntime} ({@code specs/008-spring-boot-starter} FR-001 to
 * FR-003, FR-014, contracts/starter-configuration.md): collects the saga model, checks storage,
 * transport and the Spring host SPIs, builds the runtime (not started; {@link SagaRuntimeLifecycle}
 * starts it), and exposes its {@link CommandGateway} and {@link EventPublisher}. An
 * application-defined {@code SagaRuntime} bean replaces the assembled one.
 */
@AutoConfiguration(
    after = {
      SagaForgeDomainTypesConfiguration.class,
      SagaForgeFailureConfiguration.class,
      SagaForgeTelemetryConfiguration.class,
      SpringTransactionConfiguration.class,
      PostgresStorageConfiguration.class,
      InMemoryTransportConfiguration.class,
      SpringHostConfiguration.class
    })
@ConditionalOnProperty(
    prefix = "saga-forge",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
@ConditionalOnClass(SagaRuntime.class)
@EnableConfigurationProperties(SagaForgeProperties.class)
public class SagaRuntimeConfiguration {

  @Bean
  @ConditionalOnMissingBean
  public SagaModelCollector sagaForgeModelCollector(
      ConfigurableListableBeanFactory beanFactory,
      SagaForgeProperties properties,
      ObjectProvider<SagaModelContributor> contributors,
      ObjectProvider<DomainTypes> domainTypes) {
    return new SagaModelCollector(
        beanFactory,
        properties.getScanPackages(),
        contributors,
        domainTypes.getIfAvailable(DomainTypes::builtIn));
  }

  /**
   * The model's message types by stable name ({@code specs/024-stable-message-names}), which the
   * message stores read payload types through.
   */
  @Bean
  @ConditionalOnMissingBean
  public MessageTypes sagaForgeMessageTypes(SagaModelCollector collector) {
    return collector.collectMessageTypes();
  }

  @Bean
  @ConditionalOnMissingBean(SagaRuntime.class)
  public SagaRuntime sagaRuntime(
      ConfigurableListableBeanFactory beanFactory,
      SagaForgeProperties properties,
      SagaModelCollector collector,
      ObjectProvider<StorageProvider> storage,
      ObjectProvider<SagaContextStore> contextStore,
      ObjectProvider<TransactionBoundary> transactions,
      ObjectProvider<EventDispatcher> dispatcher,
      ObjectProvider<Outbox> outbox,
      ObjectProvider<SagaObjectProvider> sagaObjects,
      ObjectProvider<HandlerInstanceProvider> handlerInstances,
      ObjectProvider<HandlerParameterResolver> parameterResolvers,
      ObjectProvider<AggregateResolver> aggregateResolvers,
      ObjectProvider<SagaForgeTelemetry> telemetry,
      ObjectProvider<Clock> clock,
      ObjectProvider<DomainTypes> domainTypes,
      ObjectProvider<AggregateEventSource> eventSources,
      ObjectProvider<MetadataAccessor> metadataAccessor,
      ObjectProvider<SagaRuntimeCustomizer> customizers,
      ObjectProvider<FailureClassifiers> failureClassifiers,
      ObjectProvider<TransportProperties> transportProperties,
      Environment environment) {
    properties.validate();
    StorageDetection detection = new StorageDetection(beanFactory.getBeanClassLoader());
    detection.checkSelection(properties.getStorage().getType());
    StorageProvider storageProvider = storage.getIfAvailable();
    SagaContextStore contexts = contextStore.getIfAvailable();
    if (storageProvider == null || contexts == null) {
      throw detection.missingStorage();
    }
    EventDispatcher eventDispatcher = dispatcher.getIfAvailable();
    if (eventDispatcher == null) {
      throw new SagaForgeConfigurationException(
          "No Saga Forge transport was assembled.",
          "Keep saga-forge-transport-inmemory on the class path with a configured storage module, or define"
              + " your own EventDispatcher and Outbox beans.");
    }
    TransactionBoundary boundary = transactions.getIfAvailable();
    if (boundary == null) {
      throw new SagaForgeConfigurationException(
          "No TransactionBoundary is available.",
          "Configure a DataSource and a PlatformTransactionManager, or define a TransactionBoundary bean.");
    }

    DomainTypes vocabularies = domainTypes.getIfAvailable(DomainTypes::builtIn);
    List<Class<?>> model = collector.collect();
    new ModelHostChecks(
            vocabularies,
            collector,
            sagaObjects.getIfAvailable(),
            handlerInstances.getIfAvailable(),
            aggregateResolvers)
        .verify(model);

    SagaRuntime.Builder builder =
        SagaRuntime.builder()
            .domainTypes(vocabularies)
            .register(model.toArray(Class<?>[]::new))
            .storage(storageProvider)
            .contextStore(contexts)
            .transactions(boundary)
            .dispatcher(eventDispatcher)
            .maxTotalRetryBackoff(properties.getRuntime().getMaxTotalRetryBackoff())
            .outcomeEvents(properties.getOutcomeEvents().isEnabled())
            .commandFailedEvents(properties.getCommandFailedEvents().isEnabled())
            .recovery(properties.recoverySettings())
            .clock(clock.getIfUnique(Clock::systemUTC))
            .propertyResolver(key -> Optional.ofNullable(environment.getProperty(key)));
    outbox.ifAvailable(builder::outbox);
    sagaObjects.ifAvailable(builder::sagaObjects);
    handlerInstances.ifAvailable(builder::handlerInstances);
    parameterResolvers.orderedStream().forEach(builder::parameterResolver);
    aggregateResolvers.orderedStream().forEach(builder::aggregateResolver);
    eventSources.orderedStream().forEach(builder::aggregateEventSource);
    metadataAccessor.ifAvailable(builder::metadataAccessor);
    failureClassifiers.ifAvailable(builder::failureClassifiers);
    transportProperties.ifAvailable(
        transport ->
            CommandBudgetChecks.verify(transport.commandRetry().keySet(), model, vocabularies));
    SagaForgeTelemetry resolved = telemetry.getIfAvailable(SagaForgeTelemetry::none);
    builder.openTelemetry(resolved.openTelemetry()).telemetry(resolved.settings());
    customizers.orderedStream().forEach(customizer -> customizer.customize(builder));
    return builder.build();
  }

  @Bean
  @ConditionalOnMissingBean
  public CommandGateway sagaForgeCommandGateway(ConfigurableListableBeanFactory beanFactory) {
    return soleRuntime(beanFactory).commandGateway();
  }

  @Bean
  @ConditionalOnMissingBean
  public EventPublisher sagaForgeEventPublisher(ConfigurableListableBeanFactory beanFactory) {
    return soleRuntime(beanFactory).eventPublisher();
  }

  @Bean
  @ConditionalOnMissingBean
  public SagaRuntimeLifecycle sagaForgeRuntimeLifecycle(
      ConfigurableListableBeanFactory beanFactory) {
    return new SagaRuntimeLifecycle(
        soleRuntime(beanFactory),
        () -> {
          if (beanFactory.getBeanProvider(HandlerInstanceProvider.class).getIfAvailable()
              instanceof SpringHandlerInstanceProvider spring) {
            spring.verifyInstances();
          }
        });
  }

  /**
   * @throws SagaForgeConfigurationException naming the beans if there are several runtimes (FR-003)
   */
  private static SagaRuntime soleRuntime(ConfigurableListableBeanFactory beanFactory) {
    String[] names = beanFactory.getBeanNamesForType(SagaRuntime.class);
    if (names.length > 1) {
      throw new SagaForgeConfigurationException(
          "Several SagaRuntime beans are defined: "
              + String.join(", ", names)
              + "; Saga Forge supports one runtime per application.",
          "Keep a single SagaRuntime bean.");
    }
    return beanFactory.getBean(SagaRuntime.class);
  }
}
