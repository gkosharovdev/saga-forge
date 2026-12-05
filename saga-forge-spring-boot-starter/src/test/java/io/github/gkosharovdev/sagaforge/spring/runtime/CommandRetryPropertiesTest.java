package io.github.gkosharovdev.sagaforge.spring.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.spi.Outbox;
import io.github.gkosharovdev.sagaforge.runtime.support.CapturingOutbox;
import io.github.gkosharovdev.sagaforge.runtime.support.InMemoryTransactionBoundary;
import io.github.gkosharovdev.sagaforge.spring.SagaForgeConfigurationException;
import io.github.gkosharovdev.sagaforge.spring.support.StarterRunner;
import io.github.gkosharovdev.sagaforge.spring.transport.TransportProperties;
import io.github.gkosharovdev.sagaforge.transport.inmemory.CommandRetrySettings;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * {@code saga-forge.transport.commands[<class>].*} (specs/022-outbox-failure-policy
 * contracts/command-retry-budget.md "Starter validation", starter-integration.md S1).
 */
class CommandRetryPropertiesTest {

  @Command(delivery = CommandDelivery.OUTBOX)
  public record ChargeCard(String invoiceId) {}

  public static class Billing {
    @CommandHandler
    public void charge(ChargeCard command) {}
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(TransportProperties.class)
  static class Transport {}

  private final ApplicationContextRunner runner =
      StarterRunner.withDoubles(StarterRunner.runner(), OverridesTest.Plain.class, Billing.class)
          .withBean(Billing.class, Billing::new)
          .withBean(
              Outbox.class,
              () ->
                  CapturingOutbox.inTransaction(new InMemoryTransactionBoundary())
                      .supportingCommands())
          .withUserConfiguration(Transport.class);

  private static final String PREFIX =
      "saga-forge.transport.commands[" + ChargeCard.class.getName() + "]";

  @Test
  @DisplayName("an entry binds and becomes the transport's per-command setting")
  void binds() {
    runner
        .withPropertyValues(PREFIX + ".max-attempts=8", PREFIX + ".initial-backoff=2s")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(
                      context
                          .getBean(TransportProperties.class)
                          .toSettings()
                          .commandRetry()
                          .get(ChargeCard.class.getName()))
                  .isEqualTo(new CommandRetrySettings(8, Duration.ofSeconds(2), null, null));
            });
  }

  @Test
  @DisplayName("a key that is not an outbox command of the model fails startup")
  void unknownKey() {
    runner
        .withPropertyValues("saga-forge.transport.commands[com.example.Typo].max-attempts=3")
        .run(
            context ->
                assertThat(context.getStartupFailure())
                    .rootCause()
                    .isInstanceOf(SagaForgeConfigurationException.class)
                    .hasMessageContaining("com.example.Typo")
                    .hasMessageContaining(ChargeCard.class.getName()));
  }

  @Test
  @DisplayName("an invalid value fails startup naming the entry")
  void invalidValue() {
    runner
        .withPropertyValues(PREFIX + ".max-attempts=0")
        .run(
            context ->
                assertThat(context.getStartupFailure())
                    .rootCause()
                    .isInstanceOf(SagaForgeConfigurationException.class)
                    .hasMessageContaining(PREFIX));
  }
}
