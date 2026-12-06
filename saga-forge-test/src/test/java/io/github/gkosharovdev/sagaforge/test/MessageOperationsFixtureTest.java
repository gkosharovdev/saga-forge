package io.github.gkosharovdev.sagaforge.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.event.DomainEvents;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.operations.MessageListing;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperationResult;
import io.github.gkosharovdev.sagaforge.core.operations.MessageRejection;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorActionKind;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorRequest;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailureReaction;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.test.fixtures.Mailing;
import io.github.gkosharovdev.sagaforge.test.fixtures.Mailing.SendWelcome;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Operator actions on given-up outbox commands in the fixture ({@code specs/023-message-operations}
 * US5): {@code messages()}, {@code whenMessageOperator} and {@code expectCommandDiscarded}, decided
 * by the rules the message stores apply.
 */
class MessageOperationsFixtureTest {

  private static final OperatorRequest ALICE = new OperatorRequest("alice", "mail server restored");

  @Test
  @DisplayName(
      "a command sent outside a saga is set aside ANNOUNCED, redelivered once fixed, then CONSUMED")
  void redeliverFixedCommand() {
    Attached attached = attach();
    send(attached, "u-1");
    StoredMessage setAside = onlySetAside(attached.fixture());
    assertThat(setAside.senderReaction()).isEqualTo(CommandFailureReaction.ANNOUNCED);
    assertThat(setAside.setAsideReason()).isEqualTo(SetAsideCommands.FINAL_FAILURE);
    assertThat(setAside.lastFailure().exceptionType())
        .isEqualTo(Mailing.MailRejected.class.getName());
    assertThat(setAside.payload()).isNull();
    assertThat(attached.fixture().messages().find(setAside.messageId()).orElseThrow().payload())
        .isEqualTo(new SendWelcome("u-1"));

    attached.mailer().failing = false;
    Then then =
        attached
            .fixture()
            .whenMessageOperator(
                messages ->
                    assertThat(messages.redeliver(setAside.messageId(), ALICE).applied()).isTrue());

    then.expectNoCommandSetAside();
    assertThat(attached.mailer().sent).containsExactly(new SendWelcome("u-1"));
    StoredMessage consumed = attached.fixture().messages().find(setAside.messageId()).orElseThrow();
    assertThat(consumed.status()).isEqualTo(MessageStatus.CONSUMED);
    assertThat(consumed.operatorAction().kind()).isEqualTo(OperatorActionKind.REDELIVERED);
    assertThat(consumed.operatorAction().operator()).isEqualTo("alice");
    assertThat(attached.fixture().messages().redeliver(setAside.messageId(), ALICE))
        .isEqualTo(MessageOperationResult.NotApplied.wrongStatus(MessageStatus.CONSUMED));
  }

  @Test
  @DisplayName("a redelivery that fails again is set aside again, with a fresh attempt count")
  void redeliveryFailsAgain() {
    Attached attached = attach();
    send(attached, "u-2");
    String id = onlySetAside(attached.fixture()).messageId();

    attached
        .fixture()
        .whenMessageOperator(messages -> messages.redeliver(id, ALICE))
        .expectCommandSetAside(SendWelcome.class, FailureClassification.FINAL);

    StoredMessage again = onlySetAside(attached.fixture());
    assertThat(again.messageId()).isEqualTo(id);
    assertThat(again.attempts()).isEqualTo(1);
    assertThat(again.operatorAction().kind()).isEqualTo(OperatorActionKind.REDELIVERED);
  }

  @Test
  @DisplayName("a discarded command is CANCELLED, never delivered, and cannot be redelivered")
  void discard() {
    Attached attached = attach();
    send(attached, "u-3");
    String id = onlySetAside(attached.fixture()).messageId();
    attached.mailer().failing = false;

    attached
        .fixture()
        .whenMessageOperator(messages -> assertThat(messages.discard(id, ALICE).applied()).isTrue())
        .expectCommandDiscarded(SendWelcome.class)
        .expectNoCommandSetAside();

    assertThat(attached.mailer().sent).isEmpty();
    assertThat(attached.fixture().messages().find(id).orElseThrow().status())
        .isEqualTo(MessageStatus.CANCELLED);
    assertThat(attached.fixture().messages().redeliver(id, ALICE))
        .isEqualTo(MessageOperationResult.NotApplied.wrongStatus(MessageStatus.CANCELLED));
  }

  @Test
  @DisplayName("expectCommandDiscarded fails while the command is only set aside")
  void expectDiscardedFails() {
    Attached attached = attach();
    Then then = send(attached, "u-4");

    assertThatThrownBy(() -> then.expectCommandDiscarded(SendWelcome.class))
        .isInstanceOf(SagaExpectationError.class)
        .hasMessageContaining("SendWelcome")
        .hasMessageContaining("SET_ASIDE");
  }

  @Test
  @DisplayName("a saga's command whose saga compensated is refused SENDER_REACTED, naming the saga")
  void reactedSagaCommandRefused() {
    Attached attached = attach();
    attached
        .fixture()
        .when(new Mailing.SignedUp("u-5"))
        .expectStatus(SagaStatus.COMPENSATED)
        .expectCommandSetAside(SendWelcome.class, FailureClassification.FINAL);
    StoredMessage setAside = onlySetAside(attached.fixture());
    assertThat(setAside.senderReaction()).isEqualTo(CommandFailureReaction.SENDER_REACTED);
    assertThat(setAside.sourceSagaType()).isEqualTo(Mailing.MailingSaga.class.getName());
    assertThat(setAside.sourceSagaId()).isEqualTo("saga-1");

    assertThat(attached.fixture().messages().redeliver(setAside.messageId(), ALICE))
        .isEqualTo(
            new MessageOperationResult.NotApplied(
                MessageRejection.SENDER_REACTED, MessageStatus.SET_ASIDE, "saga-1"));
    assertThat(attached.fixture().messages().discard(setAside.messageId(), ALICE).applied())
        .isTrue();
  }

  @Test
  @DisplayName("an unknown id is NOT_FOUND, and reset forgets every kept command")
  void unknownAndReset() {
    Attached attached = attach();
    send(attached, "u-6");
    assertThat(attached.fixture().messages().redeliver("no-such-id", ALICE))
        .isEqualTo(MessageOperationResult.NotApplied.of(MessageRejection.NOT_FOUND));

    attached.fixture().reset();

    assertThat(
            attached
                .fixture()
                .messages()
                .list(
                    MessageListing.builder()
                        .statuses(java.util.EnumSet.allOf(MessageStatus.class))
                        .build())
                .messages())
        .isEmpty();
  }

  private static Then send(Attached attached, String userId) {
    return attached
        .fixture()
        .whenInvoking(() -> attached.runtime().commandGateway().send(new SendWelcome(userId)))
        .expectCommandSetAside(SendWelcome.class, FailureClassification.FINAL);
  }

  private static StoredMessage onlySetAside(SagaFixture fixture) {
    List<StoredMessage> listed =
        fixture.messages().list(MessageListing.builder().build()).messages();
    assertThat(listed).hasSize(1);
    return listed.getFirst();
  }

  private static Attached attach() {
    InMemorySagaInfrastructure infrastructure = InMemorySagaInfrastructure.builder().build();
    SwitchableMailer mailer = new SwitchableMailer();
    SagaRuntime runtime =
        AttachedRuntime.start(
            infrastructure, mailer, Mailing.MailingSaga.class, Mailing.Account.class);
    return new Attached(runtime, infrastructure.fixture(runtime), mailer);
  }

  private record Attached(SagaRuntime runtime, SagaFixture fixture, SwitchableMailer mailer) {}

  /** Rejects every mail for good until a test switches it to deliver. */
  public static final class SwitchableMailer {

    volatile boolean failing = true;
    final List<SendWelcome> sent = new CopyOnWriteArrayList<>();

    @CommandHandler
    public void handle(SendWelcome command) {
      if (failing) {
        throw new Mailing.MailRejected();
      }
      sent.add(command);
      DomainEvents.record(new Mailing.WelcomeSent(command.userId()));
    }
  }
}
