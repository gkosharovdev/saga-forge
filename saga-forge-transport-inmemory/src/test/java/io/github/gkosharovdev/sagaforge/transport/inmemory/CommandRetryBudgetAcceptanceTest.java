package io.github.gkosharovdev.sagaforge.transport.inmemory;

import static io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness.await;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.RetryPolicy;
import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.failure.ExceptionTypeClassifier;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifiers;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingReport;
import io.github.gkosharovdev.sagaforge.core.spi.OutboxCommand;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.RecordingCommandReceiver;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportUnderTest;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Each outbox command type retries by its own budget (specs/022-outbox-failure-policy US2 scenarios
 * 1, 2 and 4; SC-002).
 */
class CommandRetryBudgetAcceptanceTest {

  private static final Duration WAIT = Duration.ofSeconds(10);
  private static final int GLOBAL_ATTEMPTS = 3;

  @Command(
      delivery = CommandDelivery.OUTBOX,
      retry =
          @RetryPolicy(
              maxAttempts = 8,
              initialBackoffMillis = 1,
              multiplier = 1.5,
              maxBackoffMillis = 8,
              retryOn = UncheckedIOException.class))
  record ChargeCard(String id) {}

  @Command(
      delivery = CommandDelivery.OUTBOX,
      retry = @RetryPolicy(maxAttempts = 2, initialBackoffMillis = 1))
  record SendReceipt(String id) {}

  @Command(delivery = CommandDelivery.OUTBOX)
  record Undeclared(String id) {}

  /** A classifier-final rejection. */
  static final class CardBlocked extends RuntimeException {}

  private TransportUnderTest transport;
  private RecordingCommandReceiver commands;

  @AfterEach
  void stop() {
    transport.close();
  }

  private void start(TransportSettings settings, RuntimeException failure) {
    transport =
        new TransportUnderTest(
            settings,
            event -> new HandlingReport(event, List.of()),
            FailureClassifiers.of(
                List.of(ExceptionTypeClassifier.builder().finalOn(CardBlocked.class).build())));
    commands =
        new RecordingCommandReceiver(
            transport.boundary,
            command -> {
              throw failure;
            });
    transport.start(commands);
  }

  private static TransportSettings settings() {
    return TransportSettings.defaults()
        .withWorkers(2)
        .withMaxAttempts(GLOBAL_ATTEMPTS)
        .withBackoff(Duration.ofMillis(1), Duration.ofMillis(4))
        .withPollInterval(Duration.ofMillis(10));
  }

  private void awaitSetAside(String... messageIds) {
    await(
        () ->
            List.of(messageIds).stream()
                .allMatch(
                    id ->
                        transport.log.all().stream()
                            .anyMatch(
                                m ->
                                    m.messageId().equals(id)
                                        && m.status() == MessageStatus.SET_ASIDE)),
        WAIT,
        "the commands to be set aside");
  }

  private long attempts(Class<?> type) {
    return commands.deliveries().stream()
        .map(OutboxCommand::command)
        .filter(type::isInstance)
        .count();
  }

  private static CommandId id(Class<?> type) {
    return CommandId.of("saga-1", "step", type.getName(), 1);
  }

  @Test
  @DisplayName("budgets 8 and 2 under continuous transient failure give 8 and 2 attempts")
  void ownBudgets() {
    start(settings(), new UncheckedIOException(new java.io.IOException("reset")));

    String charge = transport.sendCommand(new ChargeCard("c-1"), id(ChargeCard.class));
    String receipt = transport.sendCommand(new SendReceipt("r-1"), id(SendReceipt.class));
    String other = transport.sendCommand(new Undeclared("u-1"), id(Undeclared.class));

    awaitSetAside(charge, receipt, other);
    assertThat(attempts(ChargeCard.class)).isEqualTo(8);
    assertThat(attempts(SendReceipt.class)).isEqualTo(2);
    assertThat(attempts(Undeclared.class)).isEqualTo(GLOBAL_ATTEMPTS);
    assertThat(commands.reports())
        .allSatisfy(
            report ->
                assertThat(report.classification()).isEqualTo(FailureClassification.EXHAUSTED));
  }

  @Test
  @DisplayName("a property overrides the declared budget")
  void propertyOverride() {
    start(
        settings()
            .withCommandRetry(
                Map.of(ChargeCard.class.getName(), CommandRetrySettings.maxAttempts(3))),
        new UncheckedIOException(new java.io.IOException("reset")));

    awaitSetAside(transport.sendCommand(new ChargeCard("c-1"), id(ChargeCard.class)));

    assertThat(attempts(ChargeCard.class)).isEqualTo(3);
  }

  @Test
  @DisplayName("a classifier-final failure is not retried, whatever the budget")
  void classifierFinalWins() {
    start(settings(), new CardBlocked());

    awaitSetAside(transport.sendCommand(new ChargeCard("c-1"), id(ChargeCard.class)));

    assertThat(attempts(ChargeCard.class)).isEqualTo(1);
    assertThat(commands.reports())
        .singleElement()
        .satisfies(
            report -> assertThat(report.classification()).isEqualTo(FailureClassification.FINAL));
  }
}
