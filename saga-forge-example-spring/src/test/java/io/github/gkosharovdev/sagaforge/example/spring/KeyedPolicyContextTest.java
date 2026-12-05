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

/**
 * {@link ReceiptPolicy} run again for the same event, as an at-least-once listener is, in a context
 * test without a database ({@code specs/021-sender-command-identity}
 * contracts/fixture-and-spring-test.md S1, S2): one receipt, one review request.
 */
class KeyedPolicyContextTest {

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
      "S1, S2: the policy run three times for one completed order mails one receipt and, a week"
          + " later, one review request")
  void repeatedPolicyRunsSendOnce() {
    CustomerNotifications notifications = context.getBean(CustomerNotifications.class);
    ReceiptPolicy policy = context.getBean(ReceiptPolicy.class);

    context.getBean(OrderPlacement.class).place("order-11", new BigDecimal("12.00"), true);
    assertThat(sagas.instance(OrderProcessingSaga.class, "order-11").status())
        .isEqualTo(SagaStatus.COMPLETED);
    assertThat(notifications.receipts()).containsExactly("order-11");

    policy.on(new OrderCompletedEvent("order-11"));
    policy.on(new OrderCompletedEvent("order-11"));

    assertThat(notifications.receipts()).containsExactly("order-11");
    assertThat(notifications.reviewRequests()).isEmpty();
    sagas.whenTimeElapses(ReceiptPolicy.REVIEW_DELAY.plus(Duration.ofMinutes(1)));
    assertThat(notifications.reviewRequests()).containsExactly("order-11");
  }
}
