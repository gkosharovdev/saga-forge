package io.github.gkosharovdev.sagaforge.test;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import io.github.gkosharovdev.sagaforge.core.command.ScheduledCommandId;
import io.github.gkosharovdev.sagaforge.core.compensation.CompensationTrigger;
import io.github.gkosharovdev.sagaforge.core.compensation.CompensationTriggerKind;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.test.fixtures.Inquiries;
import io.github.gkosharovdev.sagaforge.test.fixtures.Inquiries.Desk;
import io.github.gkosharovdev.sagaforge.test.fixtures.Inquiries.Handled;
import io.github.gkosharovdev.sagaforge.test.fixtures.Inquiries.InquiryRaised;
import io.github.gkosharovdev.sagaforge.test.fixtures.Inquiries.InquirySaga;
import io.github.gkosharovdev.sagaforge.test.fixtures.Inquiries.NoteInquiry;
import io.github.gkosharovdev.sagaforge.test.fixtures.Inquiries.OpenInquiry;
import io.github.gkosharovdev.sagaforge.test.fixtures.Inquiries.RemindInquiry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Keyed commands in the saga test fixture ({@code specs/021-sender-command-identity}
 * contracts/fixture-and-spring-test.md F1 to F7; tasks.md T042).
 */
class KeyedCommandFixtureTest {

  private static final IdempotencyKey KEY = IdempotencyKey.of("request-42");

  private final Desk desk = new Desk(false);
  private final InMemorySagaInfrastructure infrastructure =
      InMemorySagaInfrastructure.builder().build();
  private final SagaRuntime runtime =
      AttachedRuntime.start(
          infrastructure,
          desk,
          InquirySaga.class,
          Inquiries.Inquiry.class,
          OpenInquiry.class,
          NoteInquiry.class,
          RemindInquiry.class);
  private final SagaFixture fixture = infrastructure.fixture(runtime);
  private final CommandGateway gateway = runtime.commandGateway();

  private List<Handled> handledOf(Class<?> type) {
    return desk.handled().stream().filter(handled -> type.isInstance(handled.command())).toList();
  }

  @Test
  @DisplayName(
      "F1: a keyed outbox command sent three times is recorded once and handled once, with the"
          + " keyed identity")
  void outboxCommandOnce() {
    for (int i = 0; i < 3; i++) {
      fixture.whenInvoking(() -> gateway.send(new OpenInquiry("i-1"), KEY));
    }

    String keyed = CommandId.keyed(OpenInquiry.class, KEY).value();
    assertThat(fixture.commands())
        .filteredOn(command -> command.command() instanceof OpenInquiry)
        .singleElement()
        .satisfies(command -> assertThat(command.commandId().value()).isEqualTo(keyed));
    assertThat(handledOf(OpenInquiry.class))
        .singleElement()
        .satisfies(handled -> assertThat(handled.commandId().value()).isEqualTo(keyed));
  }

  @Test
  @DisplayName(
      "F2: an immediate keyed command runs in each invocation with the same identity; the handler"
          + " deduplicates")
  void immediateCommandEachTime() {
    for (int i = 0; i < 3; i++) {
      fixture.whenInvoking(() -> gateway.send(new NoteInquiry("i-1"), KEY));
    }

    assertThat(handledOf(NoteInquiry.class))
        .hasSize(3)
        .extracting(handled -> handled.commandId().value())
        .containsOnly(CommandId.keyed(NoteInquiry.class, KEY).value());
  }

  @Test
  @DisplayName("F3: scheduled three times, it is stored once and handled once when due")
  void scheduledOnce() {
    Instant at = fixture.clock().instant().plus(Duration.ofHours(1));
    List<ScheduledCommandId> handles = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      fixture.whenInvoking(
          () -> handles.add(gateway.schedule(new RemindInquiry("i-1"), at.plusSeconds(1), KEY)));
    }

    fixture.whenTimeReaches(at.plusSeconds(1));

    assertThat(handles).containsOnly(ScheduledCommandId.of(RemindInquiry.class, KEY));
    assertThat(handledOf(RemindInquiry.class)).hasSize(1);
  }

  @Test
  @DisplayName("F4: rescheduled by key, it is not handled at the first time but once at the new")
  void rescheduled() {
    Instant first = fixture.clock().instant().plus(Duration.ofHours(1));
    Instant second = first.plus(Duration.ofHours(1));
    fixture.whenInvoking(() -> gateway.schedule(new RemindInquiry("i-1"), first, KEY));
    boolean[] moved = new boolean[1];

    fixture.whenInvoking(
        () ->
            moved[0] = gateway.reschedule(ScheduledCommandId.of(RemindInquiry.class, KEY), second));
    fixture.whenTimeReaches(first);

    assertThat(moved[0]).isTrue();
    assertThat(handledOf(RemindInquiry.class)).isEmpty();
    fixture.whenTimeReaches(second);
    assertThat(handledOf(RemindInquiry.class)).hasSize(1);
  }

  @Test
  @DisplayName(
      "F5, SF-26: cancelled by key it never runs; a later keyed schedule of the same key stores it"
          + " again and it runs once")
  void cancelled() {
    Instant at = fixture.clock().instant().plus(Duration.ofHours(1));
    fixture.whenInvoking(() -> gateway.schedule(new RemindInquiry("i-1"), at, KEY));
    boolean[] cancelled = new boolean[1];

    fixture.whenInvoking(
        () -> cancelled[0] = gateway.cancel(ScheduledCommandId.of(RemindInquiry.class, KEY)));
    fixture.whenTimeReaches(at.plusSeconds(1));
    assertThat(cancelled[0]).isTrue();
    assertThat(handledOf(RemindInquiry.class)).isEmpty();

    Instant later = at.plus(Duration.ofHours(1));
    fixture.whenInvoking(() -> gateway.schedule(new RemindInquiry("i-1"), later, KEY));
    fixture.whenInvoking(() -> gateway.schedule(new RemindInquiry("i-1"), later, KEY));
    fixture.whenTimeReaches(later.plusSeconds(1));

    assertThat(handledOf(RemindInquiry.class)).hasSize(1);
  }

  @Test
  @DisplayName(
      "SF-26: cancel and schedule again with one key in one unit of work stores the second, once")
  void cancelledAndScheduledInOneUnitOfWork() {
    Instant at = fixture.clock().instant().plus(Duration.ofHours(1));
    Instant later = at.plus(Duration.ofHours(1));
    fixture.whenInvoking(() -> gateway.schedule(new RemindInquiry("i-1"), at, KEY));

    fixture.whenInvoking(
        () -> {
          gateway.cancel(ScheduledCommandId.of(RemindInquiry.class, KEY));
          gateway.schedule(new RemindInquiry("i-1"), later, KEY);
        });
    fixture.whenTimeReaches(at.plusSeconds(1));
    assertThat(handledOf(RemindInquiry.class)).isEmpty();
    fixture.whenTimeReaches(later.plusSeconds(1));

    assertThat(handledOf(RemindInquiry.class)).hasSize(1);
  }

  @Test
  @DisplayName("F6: after reset() the same keyed send is stored and handled again, same identity")
  void afterReset() {
    fixture.whenInvoking(() -> gateway.send(new OpenInquiry("i-1"), KEY));
    CommandId before = handledOf(OpenInquiry.class).get(0).commandId();

    fixture.reset();
    fixture.whenInvoking(() -> gateway.send(new OpenInquiry("i-1"), KEY));

    assertThat(handledOf(OpenInquiry.class))
        .hasSize(2)
        .extracting(Handled::commandId)
        .containsOnly(before);
  }

  @Test
  @DisplayName(
      "F7: a step's keyed outbox command that fails for good compensates the saga; the trigger"
          + " names the command type")
  void keyedStepCommandFailure() {
    InMemorySagaInfrastructure failing =
        InMemorySagaInfrastructure.builder().outboxCommandAttempts(1).build();
    SagaRuntime failingRuntime =
        AttachedRuntime.start(
            failing, new Desk(true), InquirySaga.class, Inquiries.Inquiry.class, OpenInquiry.class);
    SagaFixture failingFixture = failing.fixture(failingRuntime);

    Then then =
        failingFixture
            .when(new InquiryRaised("i-1", "r-1"))
            .instance(InquirySaga.class, "i-1")
            .expectCommandSetAside(OpenInquiry.class, FailureClassification.FINAL)
            .expectStatus(SagaStatus.COMPENSATED);

    CompensationTrigger trigger =
        then.result().instances().get(0).compensationTrigger().orElseThrow();
    assertThat(trigger.kind()).isEqualTo(CompensationTriggerKind.COMMAND_FAILED);
    assertThat(trigger.commandType()).isEqualTo(OpenInquiry.class.getName());
  }

  @Test
  @DisplayName(
      "Record-and-answer: two sagas sending the same key record one command (no handler runs)")
  void recordAndAnswerMode() {
    SagaFixture recording =
        SagaFixture.of(InquirySaga.class, Inquiries.Inquiry.class).register(Desk.class).build();
    recording.when(new InquiryRaised("i-1", "r-1"));

    recording.when(new InquiryRaised("i-2", "r-1"));

    assertThat(recording.commands())
        .singleElement()
        .satisfies(
            command ->
                assertThat(command.commandId().value())
                    .isEqualTo(
                        CommandId.keyed(OpenInquiry.class, IdempotencyKey.of("request", "r-1"))
                            .value()));
  }
}
