package io.github.gkosharovdev.sagaforge.spring.actuator;

import io.github.gkosharovdev.sagaforge.core.operations.MessageOperations;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStore;
import io.github.gkosharovdev.sagaforge.spring.modulith.ModulithInteropConfiguration;
import io.github.gkosharovdev.sagaforge.spring.runtime.SagaRuntimeConfiguration;
import io.github.gkosharovdev.sagaforge.spring.transport.InMemoryTransportConfiguration;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.autoconfigure.endpoint.condition.ConditionalOnAvailableEndpoint;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * The {@code sagamessages} Actuator endpoint over the transport's {@link MessageOperations} ({@code
 * specs/023-message-operations} contracts/actuator-endpoint.md). Registered when Actuator is on the
 * class path; switched by Spring Boot's {@code management.endpoint.sagamessages.*} and {@code
 * management.endpoints.web.exposure.*}. Answers 503 when the messages live in Spring Modulith's
 * event publication registry or no Saga Forge transport is configured.
 */
@AutoConfiguration(
    after = {
      SagaRuntimeConfiguration.class,
      InMemoryTransportConfiguration.class,
      ModulithInteropConfiguration.class
    })
@ConditionalOnProperty(
    prefix = "saga-forge",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
@ConditionalOnClass(
    name = {
      "org.springframework.boot.actuate.endpoint.annotation.Endpoint",
      "org.springframework.boot.actuate.autoconfigure.endpoint.condition.ConditionalOnAvailableEndpoint"
    })
public class SagaMessagesEndpointConfiguration {

  static final String MODULITH =
      "message operations are not available: the messages live in Spring Modulith's event"
          + " publication registry; use its tools";
  static final String NO_TRANSPORT =
      "message operations are not available: no Saga Forge transport is configured";

  @Bean
  @ConditionalOnMissingBean
  @ConditionalOnAvailableEndpoint(endpoint = SagaMessagesEndpoint.class)
  public SagaMessagesEndpoint sagaMessagesEndpoint(
      ObjectProvider<MessageOperations> operations, ObjectProvider<MessageStore> stores) {
    return new SagaMessagesEndpoint(
        () -> {
          if (isModulithRegistry(stores.getIfAvailable())) {
            return Optional.empty();
          }
          return Optional.ofNullable(operations.getIfAvailable());
        },
        () -> isModulithRegistry(stores.getIfAvailable()) ? MODULITH : NO_TRANSPORT);
  }

  private static boolean isModulithRegistry(MessageStore store) {
    return store != null
        && store
            .getClass()
            .getName()
            .equals("io.github.gkosharovdev.sagaforge.spring.modulith.ModulithMessageStore");
  }
}
