package io.github.gkosharovdev.sagaforge.transport.inmemory;

import static io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness.await;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.failure.ExceptionTypeClassifier;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifiers;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingReport;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.RecordingCommandReceiver;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportUnderTest;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The relay classifies a failed outbox command through the configured classifiers before the
 * markers (specs/022-outbox-failure-policy US1 scenarios 1 and 2, C1).
 */
class RelayClassificationTest {

  private static final Duration WAIT = Duration.ofSeconds(5);
  private static final int MAX_ATTEMPTS = 3;
  private static final TransportSettings SETTINGS =
      TransportSettings.defaults()
          .withWorkers(2)
          .withMaxAttempts(MAX_ATTEMPTS)
          .withBackoff(Duration.ofMillis(1), Duration.ofMillis(4))
          .withPollInterval(Duration.ofMillis(20));
  private static final CommandId SENT =
      CommandId.of("saga-1", "reserve", ReserveSeat.class.getName(), 1);

  record ReserveSeat(String seatId) {}

  /** An unmarked business rejection, as a jMolecules-only domain throws it. */
  static final class SeatTaken extends RuntimeException {
    SeatTaken() {
      super("seat taken");
    }
  }

  private TransportUnderTest transport;
  private RecordingCommandReceiver commands;

  @AfterEach
  void stop() {
    transport.close();
  }

  private void startWith(FailureClassifiers classifiers, Consumer<Object> handler) {
    transport =
        new TransportUnderTest(
            SETTINGS, event -> new HandlingReport(event, List.of()), classifiers);
    commands = new RecordingCommandReceiver(transport.boundary, handler);
    transport.start(commands);
  }

  private void awaitSetAside(String messageId) {
    await(
        () ->
            transport.log.all().stream()
                .anyMatch(
                    m -> m.messageId().equals(messageId) && m.status() == MessageStatus.SET_ASIDE),
        WAIT,
        "the command to be set aside");
  }

  @Test
  @DisplayName(
      "a configured final type in the handler's cause chain is reported FINAL after one attempt")
  void configuredFinalType() {
    startWith(
        FailureClassifiers.of(
            List.of(ExceptionTypeClassifier.builder().finalOn(SeatTaken.class).build())),
        command -> {
          throw new IllegalStateException("wrapped", new SeatTaken());
        });

    String id = transport.sendCommand(new ReserveSeat("12A"), SENT);

    awaitSetAside(id);
    assertThat(commands.deliveries()).hasSize(1);
    assertThat(commands.reports())
        .singleElement()
        .satisfies(
            report -> {
              assertThat(report.classification()).isEqualTo(FailureClassification.FINAL);
              assertThat(report.causeType()).isEqualTo(IllegalStateException.class.getName());
              assertThat(report.causes().types())
                  .containsExactly(
                      IllegalStateException.class.getName(), SeatTaken.class.getName());
              assertThat(report.causes().decidingType()).isEqualTo(SeatTaken.class.getName());
            });
    await(
        () -> !transport.logger.byEvent("saga.transport.setAside").isEmpty(),
        WAIT,
        "the set-aside warning");
    assertThat(transport.logger.byEvent("saga.transport.setAside"))
        .singleElement()
        .satisfies(
            logged ->
                assertThat(logged.keys())
                    .containsEntry("source", "CLASSIFIER")
                    .containsEntry("decidedBy", SeatTaken.class.getName()));
  }

  @Test
  @DisplayName("an unconfigured unmarked failure still retries to maxAttempts, decided by none")
  void unconfiguredStillRetries() {
    startWith(
        FailureClassifiers.of(
            List.of(ExceptionTypeClassifier.builder().finalOn(SeatTaken.class).build())),
        command -> {
          throw new IllegalArgumentException("bug");
        });

    String id = transport.sendCommand(new ReserveSeat("12A"), SENT);

    awaitSetAside(id);
    assertThat(commands.deliveries()).hasSize(MAX_ATTEMPTS);
    assertThat(commands.reports())
        .singleElement()
        .satisfies(
            report -> {
              assertThat(report.classification()).isEqualTo(FailureClassification.EXHAUSTED);
              assertThat(report.causes().decidingType()).isNull();
            });
  }
}
