package io.github.gkosharovdev.sagaforge.example.spring;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.command.CommandFailed;
import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.example.spring.commands.SendReceiptCommand;
import io.github.gkosharovdev.sagaforge.spring.test.SagaForgeTestMode;
import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * A receipt the outbox gives up on reaches {@link UndeliverableReceipts} as a {@code CommandFailed}
 * event, in a context test without a database ({@code specs/022-outbox-failure-policy} US1, US2,
 * US5): an address rejection, final by the application's type list, after one attempt; an
 * unavailable mailbox after {@link SendReceiptCommand}'s own budget of three. The order's saga
 * completed before the receipt was sent and stays completed.
 */
class CommandFailedPolicyContextTest {

  private ConfigurableApplicationContext context;
  private SagaFixture sagas;

  @BeforeEach
  void start() {
    context =
        new SpringApplicationBuilder(OrderApplication.class, MapRepositoriesConfiguration.class)
            .initializers(SagaForgeTestMode.initializer())
            .web(WebApplicationType.NONE)
            .properties("spring.autoconfigure.exclude=" + OrderApplicationContextTest.NO_DATABASE)
            .run();
    sagas = SagaForgeTestMode.fixture(context);
  }

  @AfterEach
  void stop() {
    if (context != null) {
      context.close();
    }
  }

  private void placeOrder(String orderId) {
    context.getBean(OrderPlacement.class).place(orderId, new BigDecimal("12.00"), true);
  }

  @Test
  @DisplayName(
      "an address rejection is final: one attempt, one CommandFailed with the receipt's key")
  void addressRejected() {
    context
        .getBean(CustomerNotifications.class)
        .failNextReceipts(new AddressRejectedException("no such street"), 1);

    placeOrder("order-21");

    assertThat(sagas.instance(OrderProcessingSaga.class, "order-21").status())
        .isEqualTo(SagaStatus.COMPLETED);
    assertThat(context.getBean(UndeliverableReceipts.class).failures())
        .singleElement()
        .satisfies(
            failure -> {
              assertThat(failure.classification()).isEqualTo(FailureClassification.FINAL);
              assertThat(failure.attempts()).isEqualTo(1);
              assertThat(failure.causes().decidingType())
                  .isEqualTo(AddressRejectedException.class.getName());
              assertThat(failure.commandId())
                  .isEqualTo(
                      CommandId.keyed(
                          SendReceiptCommand.class, IdempotencyKey.of("receipt", "order-21")));
            });
    assertThat(context.getBean(CustomerNotifications.class).receipts()).isEmpty();
  }

  @Test
  @DisplayName(
      "an unavailable mailbox is retried by the command's own budget, then announced EXHAUSTED")
  void mailboxUnavailable() {
    context
        .getBean(CustomerNotifications.class)
        .failNextReceipts(new MailboxUnavailableException("mail service down"), 3);
    Instant before = sagas.clock().instant();

    placeOrder("order-22");

    CommandFailed failure =
        context.getBean(UndeliverableReceipts.class).failures().stream().findFirst().orElseThrow();
    assertThat(failure.classification()).isEqualTo(FailureClassification.EXHAUSTED);
    assertThat(failure.attempts()).isEqualTo(3);
    assertThat(Duration.between(before, sagas.clock().instant())).isEqualTo(Duration.ofSeconds(3));
    assertThat(context.getBean(UndeliverableReceipts.class).anyFinal()).isFalse();
  }

  @Test
  @DisplayName("a receipt that fails once and then goes through announces nothing")
  void recovered() {
    context
        .getBean(CustomerNotifications.class)
        .failNextReceipts(new MailboxUnavailableException("mail service down"), 1);

    placeOrder("order-23");

    assertThat(context.getBean(CustomerNotifications.class).receipts()).containsExactly("order-23");
    assertThat(context.getBean(UndeliverableReceipts.class).failures()).isEmpty();
  }
}
