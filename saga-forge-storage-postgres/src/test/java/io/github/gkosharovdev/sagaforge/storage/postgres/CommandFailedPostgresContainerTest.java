package io.github.gkosharovdev.sagaforge.storage.postgres;

import static io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness.await;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.command.CommandFailed;
import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailure;
import io.github.gkosharovdev.sagaforge.core.spi.CommandReceiver;
import io.github.gkosharovdev.sagaforge.core.spi.LocalTransaction;
import io.github.gkosharovdev.sagaforge.core.spi.OutboxCommand;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.BillingSaga;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.CardDeclined;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.CardService;
import io.github.gkosharovdev.sagaforge.transport.inmemory.fixtures.ChargeCard;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Property 53 over {@link PostgresMessageStore} (specs/022-outbox-failure-policy
 * contracts/command-failed-event.md F4): a keyed non-saga command given up on is set aside with
 * exactly one {@code CommandFailed} row, also when the report fails once after the set-aside's
 * statement.
 */
@Tag("container")
class CommandFailedPostgresContainerTest {

  private static final Duration WAIT = Duration.ofSeconds(15);
  private static final IdempotencyKey KEY = IdempotencyKey.of("invoice", "i-1");
  private static final CommandId KEYED = CommandId.keyed(ChargeCard.class, KEY);

  @BeforeEach
  void resetDatabase() {
    PostgresTestSupport.reset();
  }

  @Test
  @DisplayName("Property 53: one CommandFailed row and the command set aside, despite a crash")
  void exactlyOnce() {
    AtomicInteger failuresLeft = new AtomicInteger(1);
    try (PostgresTransportHarness harness =
        new PostgresTransportHarness(
            TransportHarness.FAST, BillingSaga.class, CardService.class, ChargeCard.class)) {
      harness.cards.decline();
      harness.engine().commandGateway().send(new ChargeCard("i-1"), KEY);
      harness.start(commands -> failingOnceAfterSetAside(commands, failuresLeft));

      await(
          () ->
              harness.messagesOf(CommandFailed.class).stream()
                  .anyMatch(m -> m.status() == MessageStatus.CONSUMED),
          WAIT,
          "the CommandFailed event to be delivered");

      assertThat(failuresLeft.get()).isNegative();
      assertThat(harness.messagesOf(ChargeCard.class))
          .singleElement()
          .satisfies(
              message -> {
                assertThat(message.messageId()).isEqualTo(KEYED.value());
                assertThat(message.status()).isEqualTo(MessageStatus.SET_ASIDE);
              });
      StoredMessage row = harness.messagesOf(CommandFailed.class).get(0);
      assertThat(harness.messagesOf(CommandFailed.class)).hasSize(1);
      assertThat(harness.receiver().delivered())
          .filteredOn(CommandFailed.class::isInstance)
          .singleElement()
          .satisfies(
              delivered -> {
                CommandFailed event = (CommandFailed) delivered;
                assertThat(event.commandId()).isEqualTo(KEYED);
                assertThat(event.classification()).isEqualTo(FailureClassification.FINAL);
                assertThat(event.causes().decidingType()).isEqualTo(CardDeclined.class.getName());
              });
      assertThat(row.status()).isEqualTo(MessageStatus.CONSUMED);
    }
  }

  private static CommandReceiver failingOnceAfterSetAside(
      CommandReceiver commands, AtomicInteger failuresLeft) {
    return new CommandReceiver() {
      @Override
      public void receive(OutboxCommand delivery) {
        commands.receive(delivery);
      }

      @Override
      public void receiveFailure(CommandFailure failure, Consumer<LocalTransaction> inTransaction) {
        commands.receiveFailure(
            failure,
            tx -> {
              inTransaction.accept(tx);
              if (failuresLeft.getAndDecrement() > 0) {
                throw new IllegalStateException("crash after the set-aside");
              }
            });
      }
    };
  }
}
