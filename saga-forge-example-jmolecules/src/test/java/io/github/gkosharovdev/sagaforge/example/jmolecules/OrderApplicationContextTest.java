package io.github.gkosharovdev.sagaforge.example.jmolecules;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.example.jmolecules.application.JMoleculesOrderApplication;
import io.github.gkosharovdev.sagaforge.example.jmolecules.application.OrderPlacement;
import io.github.gkosharovdev.sagaforge.example.jmolecules.application.OrderProcessingSaga;
import io.github.gkosharovdev.sagaforge.example.jmolecules.application.OrderRepository;
import io.github.gkosharovdev.sagaforge.example.jmolecules.domain.Order;
import io.github.gkosharovdev.sagaforge.example.jmolecules.domain.OrderId;
import io.github.gkosharovdev.sagaforge.example.jmolecules.domain.Payments;
import io.github.gkosharovdev.sagaforge.spring.test.SagaForgeTestMode;
import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import java.math.BigDecimal;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

/**
 * The jMolecules example as a context test without a database ({@code
 * specs/020-spring-context-tests} T038, FR-022): the three scenarios of {@link
 * JMoleculesExampleContainerTest}, each done when the call returns. The example's own JDBC {@link
 * OrderRepository} is replaced, under the same bean name, by {@link InMemoryOrderRepository}; Saga
 * Forge's test mode replaces only Saga Forge's storage.
 */
class OrderApplicationContextTest {

  /** The JDBC data source, its transactions, SQL initialisation and the JDBC client. */
  static final String NO_DATABASE =
      "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
          + "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration,"
          + "org.springframework.boot.jdbc.autoconfigure.DataSourceInitializationAutoConfiguration,"
          + "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration,"
          + "org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration";

  private static ConfigurableApplicationContext context;
  private static SagaFixture sagas;

  /**
   * Replaces the example's repository bean. A plain class, not a {@code @Configuration}, so the
   * example's component scan, which covers this package, never picks it up in other tests.
   */
  static class InMemoryOrders {

    @Bean
    OrderRepository orderRepository() {
      return new InMemoryOrderRepository();
    }
  }

  @BeforeAll
  static void start() {
    context =
        new SpringApplicationBuilder(JMoleculesOrderApplication.class, InMemoryOrders.class)
            .initializers(SagaForgeTestMode.initializer())
            .web(WebApplicationType.NONE)
            .properties(
                "spring.autoconfigure.exclude=" + NO_DATABASE,
                "spring.main.allow-bean-definition-overriding=true")
            .run();
    sagas = SagaForgeTestMode.fixture(context);
  }

  @AfterAll
  static void stop() {
    if (context != null) {
      context.close();
    }
  }

  private static Order order(String id) {
    return context.getBean(OrderRepository.class).findById(new OrderId(id)).orElseThrow();
  }

  @Test
  @DisplayName("an order in stock is paid for and completed")
  void completes() {
    context.getBean(OrderPlacement.class).place("jm-1", new BigDecimal("42.00"), true);

    assertThat(sagas.instance(OrderProcessingSaga.class, "jm-1").status())
        .isEqualTo(SagaStatus.COMPLETED);
    assertThat(order("jm-1").status()).isEqualTo(Order.Status.COMPLETED);
    assertThat(context.getBean(Payments.class).charges())
        .containsEntry("pay-jm-1", new BigDecimal("42.00"));
  }

  @Test
  @DisplayName("a stock shortage after payment is compensated: the payment is refunded")
  void compensates() {
    context.getBean(OrderPlacement.class).place("jm-2", new BigDecimal("9.99"), false);

    assertThat(sagas.instance(OrderProcessingSaga.class, "jm-2").status())
        .isEqualTo(SagaStatus.COMPENSATED);
    assertThat(order("jm-2").status()).isEqualTo(Order.Status.OUT_OF_STOCK);
    assertThat(context.getBean(Payments.class).refunds()).containsValue(new BigDecimal("9.99"));
  }

  @Test
  @DisplayName("a declined payment fails the saga")
  void fails() {
    context.getBean(OrderPlacement.class).place("jm-3", new BigDecimal("-1.00"), true);

    assertThat(sagas.instance(OrderProcessingSaga.class, "jm-3").status())
        .isEqualTo(SagaStatus.FAILED);
    // saga-forge.failures.final-types makes the domain's plain exception final (022).
    assertThat(sagas.instance(OrderProcessingSaga.class, "jm-3").failure().orElseThrow())
        .satisfies(
            failure -> {
              assertThat(failure.classification()).isEqualTo(FailureClassification.FINAL);
              assertThat(failure.causes().decidingType())
                  .isEqualTo(
                      io.github.gkosharovdev.sagaforge.example.jmolecules.domain.PaymentDeclined
                          .class
                          .getName());
            });
    assertThat(order("jm-3").status()).isEqualTo(Order.Status.PLACED);
  }
}
