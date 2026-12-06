package io.github.gkosharovdev.sagaforge.example.spring;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.example.spring.events.OrderCompletedEvent;
import io.github.gkosharovdev.sagaforge.spring.test.SagaForgeTestMode;
import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import java.math.BigDecimal;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link ReceiptPolicy} run again for the same event by calling its target object in a transaction
 * of the test's own, the way to test a policy whose listener is asynchronous (Spring Modulith's
 * {@code @ApplicationModuleListener} is {@code @Async}): calling such a bean runs the call on
 * another thread, which then races the test's {@code whenTimeElapses}.
 */
class KeyedPolicyOwnTransactionContextTest {

  private static ConfigurableApplicationContext context;
  private static SagaFixture sagas;

  @BeforeAll
  static void start() {
    context =
        new SpringApplicationBuilder(OrderApplication.class, MapRepositoriesConfiguration.class)
            .initializers(SagaForgeTestMode.initializer())
            .web(WebApplicationType.NONE)
            .properties("spring.autoconfigure.exclude=" + OrderApplicationContextTest.NO_DATABASE)
            .run();
    sagas = SagaForgeTestMode.fixture(context);
  }

  @AfterAll
  static void stop() {
    if (context != null) {
      context.close();
    }
  }

  @Test
  @DisplayName(
      "the policy's target run twice, each in a transaction of its own, mails one receipt and one"
          + " review request")
  void repeatedRunsOfTheTargetSendOnce() {
    CustomerNotifications notifications = context.getBean(CustomerNotifications.class);
    context.getBean(OrderPlacement.class).place("order-12", new BigDecimal("12.00"), true);
    assertThat(sagas.instance(OrderProcessingSaga.class, "order-12").status())
        .isEqualTo(SagaStatus.COMPLETED);

    OrderCompletedEvent completed = new OrderCompletedEvent("order-12");
    inTransaction(() -> policy().on(completed));
    inTransaction(() -> policy().on(completed));

    assertThat(notifications.receipts()).containsExactly("order-12");
    sagas.whenTimeElapses(ReceiptPolicy.REVIEW_DELAY.plus(Duration.ofMinutes(1)));
    assertThat(notifications.reviewRequests()).containsExactly("order-12");
  }

  private static void inTransaction(Runnable work) {
    new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
        .executeWithoutResult(status -> work.run());
  }

  private static ReceiptPolicy policy() {
    return AopTestUtils.getUltimateTargetObject(context.getBean(ReceiptPolicy.class));
  }
}
