package io.github.gkosharovdev.sagaforge.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.outcome.SagaCompleted;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.test.fixtures.Mailing;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code specs/020-spring-context-tests} tasks.md T028: {@code whenInvoking}, {@code reset} and the
 * set-aside expectations, on a fixture attached to a runtime an integration assembled.
 */
class SagaFixtureWhenInvokingTest {

  @Test
  @DisplayName("whenInvoking records what the deliveries the action caused did")
  void recordsCausedDeliveries() {
    Attached attached = attach(false);

    attached
        .fixture()
        .whenInvoking(() -> attached.runtime().eventPublisher().publish(signedUp("u-1")))
        .instance(Mailing.MailingSaga.class, "u-1")
        .expectStatus(SagaStatus.COMPLETED)
        .expectCommands(new Mailing.SendWelcome("u-1"))
        .expectOutcomeEvent(SagaCompleted.class)
        .expectNoCommandSetAside();
  }

  @Test
  @DisplayName("a throwing action propagates unchanged and records nothing")
  void throwingActionPropagates() {
    Attached attached = attach(false);
    IllegalStateException failure = new IllegalStateException("boom");

    assertThatThrownBy(
            () ->
                attached
                    .fixture()
                    .whenInvoking(
                        () -> {
                          throw failure;
                        }))
        .isSameAs(failure);
  }

  @Test
  @DisplayName("reset lets a used association start a new saga again, from saga-1")
  void resetStartsAgain() {
    Attached attached = attach(false);
    SagaFixture fixture = attached.fixture();
    fixture.when(signedUp("u-1")).expectStatus(SagaStatus.COMPLETED);

    fixture.reset();

    assertThat(fixture.when(signedUp("u-1")).result().instances())
        .extracting(InstanceView::sagaId)
        .containsExactly("saga-1");
    assertThat(fixture.commands()).hasSize(1);
  }

  @Test
  @DisplayName("a command sent outside a saga and given up on is visible as set aside")
  void commandOutsideSagaSetAside() {
    Attached attached = attach(true);

    Then then =
        attached
            .fixture()
            .whenInvoking(
                () -> attached.runtime().commandGateway().send(new Mailing.SendWelcome("u-7")));

    then.expectCommandSetAside(Mailing.SendWelcome.class, FailureClassification.FINAL);
    assertThatThrownBy(then::expectNoCommandSetAside)
        .isInstanceOf(SagaExpectationError.class)
        .hasMessageContaining("SendWelcome")
        .hasMessageContaining("FINAL")
        .hasMessageContaining(Mailing.MailRejected.class.getName())
        .hasMessageContaining("1 attempt");
    assertThatThrownBy(
            () ->
                then.expectCommandSetAside(
                    Mailing.SendWelcome.class, FailureClassification.EXHAUSTED))
        .isInstanceOf(SagaExpectationError.class);
  }

  @Test
  @DisplayName("a saga's command given up on is set aside and its saga still reacts")
  void sagaCommandSetAside() {
    Attached attached = attach(true);

    attached
        .fixture()
        .when(signedUp("u-8"))
        .expectCommandSetAside(Mailing.SendWelcome.class, FailureClassification.FINAL)
        .expectStatus(SagaStatus.COMPENSATED);
  }

  @Test
  @DisplayName("an attached fixture has no aggregate store")
  void attachedHasNoAggregates() {
    SagaFixture fixture = attach(false).fixture();

    assertThatThrownBy(() -> fixture.aggregate(Mailing.Account.class, "u-1"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("not available in a Spring context test");
    assertThatThrownBy(() -> fixture.givenAggregates(new Mailing.Account()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("not available in a Spring context test");
  }

  private static Mailing.SignedUp signedUp(String userId) {
    return new Mailing.SignedUp(userId);
  }

  private static Attached attach(boolean failing) {
    InMemorySagaInfrastructure infrastructure = InMemorySagaInfrastructure.builder().build();
    SagaRuntime runtime =
        AttachedRuntime.start(
            infrastructure,
            new Mailing.Mailer(failing),
            Mailing.MailingSaga.class,
            Mailing.Account.class);
    return new Attached(runtime, infrastructure.fixture(runtime));
  }

  private record Attached(SagaRuntime runtime, SagaFixture fixture) {}
}
