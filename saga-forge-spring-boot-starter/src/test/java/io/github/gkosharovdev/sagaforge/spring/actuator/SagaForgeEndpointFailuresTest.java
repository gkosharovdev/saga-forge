package io.github.gkosharovdev.sagaforge.spring.actuator;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.annotation.RetryPolicy;
import io.github.gkosharovdev.sagaforge.core.failure.ExceptionTypeClassifier;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifiers;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.runtime.support.InMemoryTransactionBoundary;
import io.github.gkosharovdev.sagaforge.spring.SagaForgeProperties;
import io.github.gkosharovdev.sagaforge.spring.failure.CommandBudgets;
import io.github.gkosharovdev.sagaforge.transport.inmemory.CommandRetrySettings;
import io.github.gkosharovdev.sagaforge.transport.inmemory.InMemoryTransport;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.InMemoryMessageStore;
import java.util.List;
import java.util.Map;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * The {@code failures} object of the {@code sagaforge} endpoint ({@code
 * specs/022-outbox-failure-policy} contracts/starter-integration.md S6, T048).
 */
class SagaForgeEndpointFailuresTest {

  @Command(delivery = CommandDelivery.OUTBOX, retry = @RetryPolicy(maxAttempts = 8))
  record SendReceipt(String id) {}

  @Command(delivery = CommandDelivery.OUTBOX)
  record NotifyCourier(String id) {}

  @Command(delivery = CommandDelivery.OUTBOX)
  record ArchiveOrder(String id) {}

  @Command
  record ReserveStock(String id) {}

  static final class Handlers {
    @CommandHandler
    void receipt(SendReceipt command) {}

    @CommandHandler
    void courier(NotifyCourier command) {}

    @CommandHandler
    void archive(ArchiveOrder command) {}

    @CommandHandler
    void stock(ReserveStock command) {}
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(SagaForgeProperties.class)
  static class Properties {}

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(SagaForgeActuatorConfiguration.class))
          .withUserConfiguration(Properties.class)
          .withBean(
              InMemoryTransport.class,
              () ->
                  InMemoryTransport.builder()
                      .messageStore(new InMemoryMessageStore())
                      .transactions(new InMemoryTransactionBoundary())
                      .build())
          .withPropertyValues("management.endpoints.web.exposure.include=sagaforge");

  @Test
  @DisplayName("S6: the classifiers in order and whether CommandFailed events are on")
  void classifiersAndEvents() {
    ExceptionTypeClassifier byType =
        ExceptionTypeClassifier.builder().finalOn(IllegalArgumentException.class).build();
    runner
        .withBean(FailureClassifiers.class, () -> FailureClassifiers.of(List.of(byType)))
        .withPropertyValues("saga-forge.command-failed-events.enabled=false")
        .run(
            context ->
                assertThat(context.getBean(SagaForgeEndpoint.class).status())
                    .extractingByKey("failures", InstanceOfAssertFactories.MAP)
                    .containsEntry("classifiers", List.of(byType.toString()))
                    .containsEntry("commandBudgets", Map.of())
                    .containsEntry("commandFailedEvents", false));
    runner.run(
        context ->
            assertThat(context.getBean(SagaForgeEndpoint.class).status())
                .extractingByKey("failures", InstanceOfAssertFactories.MAP)
                .containsEntry("classifiers", List.of())
                .containsEntry("commandFailedEvents", true));
  }

  @Test
  @DisplayName(
      "S6: budgets that differ from the global settings, with their origin; a property beats the"
          + " annotation")
  void budgets() {
    Map<String, Object> view =
        CommandBudgets.describe(
            List.of(Handlers.class),
            DomainTypes.builtIn(),
            Map.of(
                NotifyCourier.class.getName(),
                CommandRetrySettings.maxAttempts(4),
                ArchiveOrder.class.getName(),
                new CommandRetrySettings(null, null, 2.0, null)),
            10);

    assertThat(view)
        .containsOnlyKeys(
            SendReceipt.class.getName(),
            NotifyCourier.class.getName(),
            ArchiveOrder.class.getName())
        .containsEntry(
            SendReceipt.class.getName(), Map.of("maxAttempts", 8, "origin", "annotation"))
        .containsEntry(
            NotifyCourier.class.getName(), Map.of("maxAttempts", 4, "origin", "property"))
        .containsEntry(
            ArchiveOrder.class.getName(), Map.of("maxAttempts", 10, "origin", "property"));
    assertThat(CommandBudgets.outboxCommands(List.of(Handlers.class), DomainTypes.builtIn()))
        .containsExactly(
            ArchiveOrder.class.getName(),
            NotifyCourier.class.getName(),
            SendReceipt.class.getName());
  }
}
