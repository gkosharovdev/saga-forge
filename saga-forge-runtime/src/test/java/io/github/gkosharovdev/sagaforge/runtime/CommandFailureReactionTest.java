package io.github.gkosharovdev.sagaforge.runtime;

import static io.github.gkosharovdev.sagaforge.runtime.fixtures.commandfailure.ParcelFixture.report;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailure;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailureReaction;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.commandfailure.ParcelDelivered;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.commandfailure.ParcelFixture;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.commandfailure.ParcelSaga;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.commandfailure.RefundParcel;
import io.github.gkosharovdev.sagaforge.runtime.fixtures.commandfailure.ShipParcel;
import io.github.gkosharovdev.sagaforge.runtime.support.TestTransport.Ending;
import io.github.gkosharovdev.sagaforge.runtime.support.TestTransport.SetAside;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The runtime tells the transport how it handled a given-up outbox command's report, in the
 * set-aside's own transaction ({@code specs/023-message-operations}
 * contracts/command-failure-reaction.md, the runtime table).
 */
class CommandFailureReactionTest {

  private final ParcelFixture fixture = new ParcelFixture();

  private SetAside onlySetAside() {
    return fixture.transport().setAsides().stream()
        .reduce((first, second) -> second)
        .orElseThrow(() -> new AssertionError("nothing was set aside"));
  }

  @Test
  @DisplayName("a step's command: the sender compensates → SENDER_REACTED")
  void stepSenderReacts() {
    String sagaId = fixture.packed("p-1");

    fixture
        .transport()
        .reportFailure(report(fixture.sent(ShipParcel.class), FailureClassification.FINAL, 1));

    assertThat(fixture.committed(sagaId).status()).isEqualTo(SagaStatus.COMPENSATED);
    assertThat(onlySetAside().reaction()).isEqualTo(CommandFailureReaction.SENDER_REACTED);
    assertThat(onlySetAside().ending()).isEqualTo(Ending.COMMITTED);
  }

  @Test
  @DisplayName(
      "a compensation's command while compensating: the failure is recorded → SENDER_REACTED")
  void compensationSenderReacts() {
    String sagaId = fixture.packed("p-1");
    fixture.compensating(sagaId, Set.of(ParcelSaga.PACK, ParcelSaga.PAY));
    CommandId refund = CommandId.of(sagaId, ParcelSaga.REFUND, RefundParcel.class.getName(), 1);

    fixture.transport().reportFailure(report(refund, FailureClassification.EXHAUSTED, 10));

    assertThat(fixture.committed(sagaId).status()).isEqualTo(SagaStatus.COMPENSATION_FAILED);
    assertThat(onlySetAside().reaction()).isEqualTo(CommandFailureReaction.SENDER_REACTED);
  }

  @Test
  @DisplayName("a compensation's command after the instance ended COMPENSATED → IGNORED")
  void compensationSenderAfterCompensated() {
    fixture.packed("p-1");
    fixture
        .transport()
        .reportFailure(report(fixture.sent(ShipParcel.class), FailureClassification.FINAL, 1));

    fixture
        .transport()
        .reportFailure(report(fixture.sent(RefundParcel.class), FailureClassification.FINAL, 1));

    assertThat(onlySetAside().reaction()).isEqualTo(CommandFailureReaction.IGNORED);
  }

  @Test
  @DisplayName("a missing instance → IGNORED")
  void missingIgnored() {
    CommandId unknown = CommandId.of("saga-404", ParcelSaga.PACK, ShipParcel.class.getName(), 1);

    fixture.transport().reportFailure(report(unknown, FailureClassification.FINAL, 1));

    assertThat(onlySetAside().reaction()).isEqualTo(CommandFailureReaction.IGNORED);
  }

  @Test
  @DisplayName("a terminal instance → IGNORED")
  void terminalIgnored() {
    String sagaId = fixture.packed("p-1");
    fixture.receive(new ParcelDelivered("p-1"));
    assertThat(fixture.committed(sagaId).status()).isEqualTo(SagaStatus.COMPLETED);

    fixture
        .transport()
        .reportFailure(report(fixture.sent(ShipParcel.class), FailureClassification.FINAL, 1));

    assertThat(onlySetAside().reaction()).isEqualTo(CommandFailureReaction.IGNORED);
  }

  @Test
  @DisplayName("an instance already compensating → IGNORED")
  void compensatingIgnored() {
    String sagaId = fixture.packed("p-1");
    fixture.compensating(sagaId, Set.of());

    fixture
        .transport()
        .reportFailure(report(fixture.sent(ShipParcel.class), FailureClassification.FINAL, 1));

    assertThat(onlySetAside().reaction()).isEqualTo(CommandFailureReaction.IGNORED);
  }

  @Test
  @DisplayName("a sender the saga no longer declares → IGNORED")
  void unknownSenderIgnored() {
    String sagaId = fixture.packed("p-1");
    CommandId renamed = CommandId.of(sagaId, "packRenamed", ShipParcel.class.getName(), 1);

    fixture.transport().reportFailure(report(renamed, FailureClassification.FINAL, 1));

    assertThat(onlySetAside().reaction()).isEqualTo(CommandFailureReaction.IGNORED);
  }

  @Test
  @DisplayName("a command no saga sent → ANNOUNCED")
  void unscopedAnnounced() {
    CommandId keyed = CommandId.keyed(ShipParcel.class, IdempotencyKey.of("parcel", "p-1"));

    fixture
        .transport()
        .reportFailure(
            new CommandFailure(keyed, FailureClassification.FINAL, ParcelFixture.CAUSE, 1));

    assertThat(onlySetAside().reaction()).isEqualTo(CommandFailureReaction.ANNOUNCED);
  }

  @Test
  @DisplayName("a 012-style callback still runs; the receiver's reaction is simply not seen")
  void legacyCallback() {
    fixture.packed("p-1");
    AtomicReference<Boolean> ran = new AtomicReference<>(false);

    fixture
        .engine()
        .commandReceiver()
        .receiveFailure(
            report(fixture.sent(ShipParcel.class), FailureClassification.FINAL, 1),
            tx -> ran.set(true));

    assertThat(ran.get()).isTrue();
  }
}
