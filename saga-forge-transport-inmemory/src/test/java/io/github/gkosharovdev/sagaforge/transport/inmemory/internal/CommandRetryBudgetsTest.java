package io.github.gkosharovdev.sagaforge.transport.inmemory.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.RetryPolicy;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.transport.inmemory.CommandRetrySettings;
import io.github.gkosharovdev.sagaforge.transport.inmemory.TransportSettings;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@link CommandRetryBudgets} (022 contracts/command-retry-budget.md "Resolution", "Waits"). */
class CommandRetryBudgetsTest {

  @Command(
      delivery = CommandDelivery.OUTBOX,
      retry =
          @RetryPolicy(
              maxAttempts = 8,
              initialBackoffMillis = 1_000,
              multiplier = 2.0,
              maxBackoffMillis = 5_000,
              retryOn = UncheckedIOException.class))
  record ChargeCard(String id) {}

  @Command(delivery = CommandDelivery.OUTBOX)
  record Undeclared(String id) {}

  private static final TransportSettings GLOBAL =
      TransportSettings.defaults()
          .withMaxAttempts(10)
          .withBackoff(Duration.ofSeconds(1), Duration.ofMinutes(1));

  private static CommandRetryBudgets budgets(Map<String, CommandRetrySettings> overrides) {
    return new CommandRetryBudgets(GLOBAL.withCommandRetry(overrides), DomainTypes.builtIn());
  }

  @Test
  @DisplayName("the declared budget applies, with its waits capped and its retryOn")
  void declared() {
    CommandRetryBudgets.Budget budget = budgets(Map.of()).budgetFor(ChargeCard.class.getName());

    assertThat(budget.maxAttempts()).isEqualTo(8);
    assertThat(budget.retryOn()).containsExactly(UncheckedIOException.class);
    assertThat(List.of(1, 2, 3, 4, 5).stream().map(budget::waitAfter))
        .containsExactly(
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofSeconds(4),
            Duration.ofSeconds(5),
            Duration.ofSeconds(5));
  }

  @Test
  @DisplayName("a property overrides the declaration; its unset fields fall back to it")
  void propertyOverAnnotation() {
    CommandRetryBudgets.Budget budget =
        budgets(Map.of(ChargeCard.class.getName(), CommandRetrySettings.maxAttempts(3)))
            .budgetFor(ChargeCard.class.getName());

    assertThat(budget.maxAttempts()).isEqualTo(3);
    assertThat(budget.initialBackoff()).isEqualTo(Duration.ofSeconds(1));
    assertThat(budget.maxBackoff()).isEqualTo(Duration.ofSeconds(5));
    assertThat(budget.retryOn()).containsExactly(UncheckedIOException.class);
  }

  @Test
  @DisplayName("a property on an undeclared command falls back to the global values")
  void propertyOverGlobal() {
    CommandRetryBudgets.Budget budget =
        budgets(
                Map.of(
                    Undeclared.class.getName(),
                    new CommandRetrySettings(2, Duration.ofMillis(10), 3.0, Duration.ZERO)))
            .budgetFor(Undeclared.class.getName());

    assertThat(budget.maxAttempts()).isEqualTo(2);
    assertThat(budget.waitAfter(1)).isEqualTo(Duration.ofMillis(10));
    assertThat(budget.waitAfter(3))
        .as("a zero max caps at the initial wait")
        .isEqualTo(Duration.ofMillis(10));
    assertThat(budget.retryOn()).isEmpty();
  }

  @Test
  @DisplayName("without a declaration or a property the global budget doubles its wait")
  void global() {
    CommandRetryBudgets budgets = budgets(Map.of());
    CommandRetryBudgets.Budget budget = budgets.budgetFor(Undeclared.class.getName());

    assertThat(budget.declared()).isFalse();
    assertThat(budget.maxAttempts()).isEqualTo(10);
    assertThat(budget.waitAfter(3)).isEqualTo(Duration.ofSeconds(4));
    assertThat(budgets.budgetFor("com.example.Missing").maxAttempts()).isEqualTo(10);
    assertThat(budgets.budgetFor(Undeclared.class.getName())).isSameAs(budget);
  }
}
