package io.github.gkosharovdev.sagaforge.spring.test;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.operations.MessageListing;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperationResult;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperations;
import io.github.gkosharovdev.sagaforge.core.operations.OperatorRequest;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailureReaction;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import io.github.gkosharovdev.sagaforge.spring.test.app.failure.FailurePolicyApp;
import io.github.gkosharovdev.sagaforge.spring.test.app.failure.FailurePolicyApp.NotifyPartner;
import io.github.gkosharovdev.sagaforge.spring.test.app.failure.FailurePolicyApp.PartnerRejected;
import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@code specs/023-message-operations} T048 (US5): in Spring test mode the attached fixture's
 * {@code messages()} sees an outbox command application code sent and the delivery gave up on, and
 * discards it; the context's {@code MessageOperations} bean is the same operations.
 */
class MessageOperationsTestModeTest {

  private static final OperatorRequest OPERATOR =
      new OperatorRequest("alice", "partner offboarded");

  private static ConfigurableApplicationContext context;
  private static SagaFixture sagas;
  private static CommandGateway commands;
  private static TransactionTemplate transactions;

  @BeforeAll
  static void start() {
    context =
        TestApps.run(
            FailurePolicyApp.class,
            "saga-forge.failures.final-types=" + PartnerRejected.class.getName());
    sagas = SagaForgeTestMode.fixture(context);
    commands = context.getBean(CommandGateway.class);
    transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
  }

  @AfterAll
  static void stop() {
    context.close();
  }

  @BeforeEach
  void reset() {
    sagas.reset();
  }

  @Test
  @DisplayName("a command set aside by application code is listed and discarded through messages()")
  void discardThroughFixture() {
    sagas
        .whenInvoking(
            () ->
                transactions.executeWithoutResult(
                    status -> commands.send(new NotifyPartner("p-1"))))
        .expectCommandSetAside(NotifyPartner.class, FailureClassification.FINAL);
    List<StoredMessage> listed = sagas.messages().list(MessageListing.builder().build()).messages();
    assertThat(listed)
        .singleElement()
        .satisfies(
            message -> {
              assertThat(message.payloadType()).isEqualTo(NotifyPartner.class.getName());
              assertThat(message.senderReaction()).isEqualTo(CommandFailureReaction.ANNOUNCED);
            });
    String id = listed.getFirst().messageId();

    sagas
        .whenMessageOperator(
            messages -> assertThat(messages.discard(id, OPERATOR).applied()).isTrue())
        .expectCommandDiscarded(NotifyPartner.class);

    assertThat(sagas.messages().find(id).orElseThrow().status()).isEqualTo(MessageStatus.CANCELLED);
  }

  @Test
  @DisplayName("the context's MessageOperations bean is the fixture's: a redelivery fails again")
  void beanIsTheFixtures() {
    sagas.whenInvoking(
        () -> transactions.executeWithoutResult(status -> commands.send(new NotifyPartner("p-2"))));
    MessageOperations bean = context.getBean(MessageOperations.class);
    String id = bean.list(MessageListing.builder().build()).messages().getFirst().messageId();

    MessageOperationResult result = bean.redeliver(id, OPERATOR);

    assertThat(result.applied()).isTrue();
    assertThat(sagas.messages().find(id).orElseThrow().status()).isEqualTo(MessageStatus.SET_ASIDE);
  }
}
