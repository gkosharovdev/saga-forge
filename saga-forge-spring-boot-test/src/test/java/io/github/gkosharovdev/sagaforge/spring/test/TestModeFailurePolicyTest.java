package io.github.gkosharovdev.sagaforge.spring.test;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.command.CommandFailed;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.spring.test.app.failure.FailurePolicyApp;
import io.github.gkosharovdev.sagaforge.spring.test.app.failure.FailurePolicyApp.FailedCommands;
import io.github.gkosharovdev.sagaforge.spring.test.app.failure.FailurePolicyApp.NotifyPartner;
import io.github.gkosharovdev.sagaforge.spring.test.app.failure.FailurePolicyApp.PartnerRejected;
import io.github.gkosharovdev.sagaforge.spring.test.app.failure.FailurePolicyApp.QuotaExceeded;
import io.github.gkosharovdev.sagaforge.spring.test.app.failure.FailurePolicyApp.ReportUsage;
import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@code specs/022-outbox-failure-policy} T054 (US5 scenario 4): {@code FailureClassifier} beans
 * and {@code saga-forge.failures.*} classify in test mode as in production, and a non-saga
 * command's {@code CommandFailed} reaches an application {@code @EventListener} and the attached
 * fixture's expectation.
 */
class TestModeFailurePolicyTest {

  private static ConfigurableApplicationContext context;
  private static SagaFixture sagas;
  private static CommandGateway commands;
  private static TransactionTemplate transactions;
  private static FailedCommands listener;

  @BeforeAll
  static void start() {
    context =
        TestApps.run(
            FailurePolicyApp.class,
            "saga-forge.failures.final-types=" + PartnerRejected.class.getName());
    sagas = SagaForgeTestMode.fixture(context);
    commands = context.getBean(CommandGateway.class);
    transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    listener = context.getBean(FailedCommands.class);
  }

  @AfterAll
  static void stop() {
    context.close();
  }

  @BeforeEach
  void reset() {
    sagas.reset();
    listener.clear();
  }

  private static void send(Object command) {
    transactions.executeWithoutResult(status -> commands.send(command));
  }

  @Test
  @DisplayName("a type listed in saga-forge.failures.final-types: one attempt, CommandFailed FINAL")
  void propertyFinal() {
    sagas
        .whenInvoking(() -> send(new NotifyPartner("p-1")))
        .expectCommandSetAside(NotifyPartner.class, FailureClassification.FINAL)
        .expectCommandFailed(NotifyPartner.class, FailureClassification.FINAL);

    assertThat(listener.received())
        .singleElement()
        .satisfies(
            failed -> {
              assertThat(failed.commandType()).isEqualTo(NotifyPartner.class.getName());
              assertThat(failed.attempts()).isEqualTo(1);
              assertThat(failed.causes().decidingType()).isEqualTo(PartnerRejected.class.getName());
            });
  }

  @Test
  @DisplayName("a FailureClassifier bean: one attempt, CommandFailed FINAL")
  void beanFinal() {
    sagas
        .whenInvoking(() -> send(new ReportUsage("p-2")))
        .expectCommandFailed(ReportUsage.class, FailureClassification.FINAL);

    assertThat(listener.received())
        .extracting(CommandFailed::commandType, CommandFailed::attempts)
        .containsExactly(org.assertj.core.groups.Tuple.tuple(ReportUsage.class.getName(), 1));
    assertThat(listener.received().get(0).causes().decidingType())
        .isEqualTo(QuotaExceeded.class.getName());
  }
}
