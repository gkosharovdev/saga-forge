package io.github.gkosharovdev.sagaforge.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.annotation.Aggregate;
import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;
import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.annotation.DomainEvent;
import io.github.gkosharovdev.sagaforge.core.annotation.EndSaga;
import io.github.gkosharovdev.sagaforge.core.annotation.RetryPolicy;
import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaId;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaStep;
import io.github.gkosharovdev.sagaforge.core.annotation.StartSaga;
import io.github.gkosharovdev.sagaforge.core.command.CommandFailed;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.failure.ExceptionTypeClassifier;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.test.fixtures.Courier;
import io.github.gkosharovdev.sagaforge.test.fixtures.Courier.CollectParcel;
import io.github.gkosharovdev.sagaforge.test.fixtures.Courier.CourierSaga;
import io.github.gkosharovdev.sagaforge.test.fixtures.Courier.CourierService;
import io.github.gkosharovdev.sagaforge.test.fixtures.Courier.DeliveryBooked;
import io.github.gkosharovdev.sagaforge.test.fixtures.Courier.PickupScheduled;
import io.github.gkosharovdev.sagaforge.test.fixtures.Mailing;
import java.time.Duration;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The fixture's failure policy ({@code specs/022-outbox-failure-policy} spec US5 scenarios 1 to 3,
 * tasks.md T052): classifiers, declared command budgets and {@code CommandFailed} expectations.
 */
class FixtureFailurePolicyTest {

  /** A partner rejected the request; an application type, unmarked. */
  public static final class PartnerRejected extends RuntimeException {
    public PartnerRejected() {
      super("rejected");
    }
  }

  @Aggregate
  public record Invoice(@AggregateIdentifier String invoiceId) {}

  @DomainEvent(aggregate = Invoice.class)
  public record InvoiceIssued(@AggregateIdentifier String invoiceId) {}

  @DomainEvent(aggregate = Invoice.class)
  public record InvoicePaid(@AggregateIdentifier String invoiceId) {}

  /** Three attempts, waiting 1 s then 2 s, whatever the fixture's {@code outboxCommandAttempts}. */
  @Command(
      delivery = CommandDelivery.OUTBOX,
      retry =
          @RetryPolicy(
              maxAttempts = 3,
              initialBackoffMillis = 1_000,
              multiplier = 2.0,
              maxBackoffMillis = 10_000))
  record CollectPayment(String invoiceId) {}

  static final class Collector {
    @CommandHandler
    public void handle(CollectPayment command) {
      // Recorded only.
    }
  }

  @Saga
  static final class CollectionSaga {

    @SagaId private String sagaId;

    private CommandGateway commandGateway;

    @StartSaga
    @SagaStep(associationProperty = "invoiceId")
    public void issued(InvoiceIssued event) {
      commandGateway.send(new CollectPayment(event.invoiceId()));
    }

    @EndSaga
    @SagaStep(associationProperty = "invoiceId")
    public void paid(InvoicePaid event) {
      // Terminal step.
    }
  }

  @Test
  @DisplayName("US5 1: a type a classifier makes final is given up on after one attempt")
  void classifierFinal() {
    SagaFixture fixture =
        SagaFixture.of(CourierSaga.class)
            .register(CourierService.class)
            .failCommand(CollectParcel.class, PartnerRejected::new)
            .outboxCommandAttempts(3)
            .failureClassifier(
                ExceptionTypeClassifier.builder().finalOn(PartnerRejected.class).build())
            .build();

    Then then =
        fixture
            .given(new DeliveryBooked("d-1"))
            .when(new PickupScheduled("d-1"))
            .expectStatus(SagaStatus.COMPENSATED)
            .expectCompensatedAfter(Courier.SCHEDULED)
            .expectFailure(PartnerRejected.class, FailureClassification.FINAL)
            .expectCommandSetAside(CollectParcel.class, FailureClassification.FINAL)
            .expectNoCommandFailed();

    assertThat(then.result().allAttempts())
        .filteredOn(c -> c.command() instanceof CollectParcel)
        .hasSize(1);
    assertThat(
            then.result().instances().get(0).compensationTrigger().orElseThrow().failure().causes())
        .satisfies(
            causes -> assertThat(causes.decidingType()).isEqualTo(PartnerRejected.class.getName()));
  }

  @Test
  @DisplayName(
      "US5 2: a declared budget overrides outboxCommandAttempts, and its waits advance the clock")
  void declaredBudget() {
    SagaFixture fixture =
        SagaFixture.of(CollectionSaga.class)
            .register(Collector.class)
            .failCommand(CollectPayment.class, () -> new IllegalStateException("busy"))
            .build();
    java.time.Instant start = fixture.clock().instant();

    Then then =
        fixture
            .when(new InvoiceIssued("i-1"))
            .expectStatus(SagaStatus.COMPENSATED)
            .expectFailure(IllegalStateException.class, FailureClassification.EXHAUSTED)
            .expectCommandSetAside(CollectPayment.class, FailureClassification.EXHAUSTED);

    assertThat(then.result().allAttempts())
        .filteredOn(c -> c.command() instanceof CollectPayment)
        .hasSize(3);
    assertThat(Duration.between(start, fixture.clock().instant())).isEqualTo(Duration.ofSeconds(3));
  }

  @Test
  @DisplayName("US5 3: a non-saga command given up on is announced as CommandFailed")
  void commandFailedExpectations() {
    Attached attached = attach(builder -> {});

    Then then =
        attached
            .fixture()
            .whenInvoking(
                () -> attached.runtime().commandGateway().send(new Mailing.SendWelcome("u-1")))
            .expectCommandSetAside(Mailing.SendWelcome.class, FailureClassification.FINAL)
            .expectCommandFailed(Mailing.SendWelcome.class)
            .expectCommandFailed(Mailing.SendWelcome.class, FailureClassification.FINAL);

    CommandFailed failed = then.result().commandFailures().get(0);
    assertThat(failed.commandType()).isEqualTo(Mailing.SendWelcome.class.getName());
    assertThat(failed.attempts()).isEqualTo(1);
    assertThat(failed.causes().decidingType()).isEqualTo(Mailing.MailRejected.class.getName());
    assertThat(failed.eventId()).isEqualTo(failed.commandId().value() + ":FAILED");
    assertThatThrownBy(then::expectNoCommandFailed)
        .isInstanceOf(SagaExpectationError.class)
        .hasMessageContaining("SendWelcome")
        .hasMessageContaining("FINAL")
        .hasMessageContaining(Mailing.MailRejected.class.getName());
    assertThatThrownBy(
            () ->
                then.expectCommandFailed(
                    Mailing.SendWelcome.class, FailureClassification.EXHAUSTED))
        .isInstanceOf(SagaExpectationError.class);
    assertThatThrownBy(() -> then.expectCommandFailed(CollectParcel.class))
        .isInstanceOf(SagaExpectationError.class);
  }

  @Test
  @DisplayName("US5 3: a saga's command given up on is no CommandFailed; its saga reacts")
  void sagaCommandIsNotAnnounced() {
    attach(builder -> {})
        .fixture()
        .when(new Mailing.SignedUp("u-2"))
        .expectStatus(SagaStatus.COMPENSATED)
        .expectCommandSetAside(Mailing.SendWelcome.class, FailureClassification.FINAL)
        .expectNoCommandFailed();
  }

  @Test
  @DisplayName("commandFailedEvents(false): the command is set aside, nothing is announced")
  void disabled() {
    Attached attached = attach(builder -> builder.commandFailedEvents(false));

    attached
        .fixture()
        .whenInvoking(
            () -> attached.runtime().commandGateway().send(new Mailing.SendWelcome("u-3")))
        .expectCommandSetAside(Mailing.SendWelcome.class, FailureClassification.FINAL)
        .expectNoCommandFailed();
  }

  @Test
  @DisplayName("failureClassifier and failureClassifiers do not mix")
  void builderRules() {
    ExceptionTypeClassifier classifier =
        ExceptionTypeClassifier.builder().finalOn(PartnerRejected.class).build();
    assertThatThrownBy(
            () ->
                SagaFixture.of(CourierSaga.class)
                    .failureClassifier(classifier)
                    .failureClassifiers(
                        io.github.gkosharovdev.sagaforge.core.failure.FailureClassifiers.none()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static Attached attach(Consumer<SagaRuntime.Builder> settings) {
    InMemorySagaInfrastructure infrastructure = InMemorySagaInfrastructure.builder().build();
    SagaRuntime runtime =
        AttachedRuntime.start(
            infrastructure,
            settings,
            new Mailing.Mailer(true),
            Mailing.MailingSaga.class,
            Mailing.Account.class);
    return new Attached(runtime, infrastructure.fixture(runtime));
  }

  private record Attached(SagaRuntime runtime, SagaFixture fixture) {}
}
