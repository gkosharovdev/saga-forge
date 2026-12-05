package io.github.gkosharovdev.sagaforge.core.scanner;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.annotation.RetryPolicy;
import java.io.UncheckedIOException;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Rule R34 (specs/022-outbox-failure-policy contracts/command-retry-budget.md). */
class CommandRetryRuleTest {

  @Command(
      delivery = CommandDelivery.OUTBOX,
      retry =
          @RetryPolicy(
              maxAttempts = 8,
              initialBackoffMillis = 1_000,
              multiplier = 2.0,
              maxBackoffMillis = 600_000,
              retryOn = UncheckedIOException.class))
  record ChargeCard(String id) {}

  @Command(
      delivery = CommandDelivery.OUTBOX,
      retry = {@RetryPolicy(maxAttempts = 2), @RetryPolicy(maxAttempts = 3)})
  record TwoBudgets(String id) {}

  @Command(retry = @RetryPolicy(maxAttempts = 2))
  record InUnitOfWork(String id) {}

  @Command(
      delivery = CommandDelivery.OUTBOX,
      retry =
          @RetryPolicy(
              maxAttempts = 0,
              initialBackoffMillis = -1,
              multiplier = 0.5,
              retryOn = StackOverflowError.class))
  record BadValues(String id) {}

  @Command(delivery = CommandDelivery.OUTBOX, retry = @RetryPolicy(initialBackoffMillis = 5))
  record OneAttemptWithBackoff(String id) {}

  static final class Handlers {
    @CommandHandler
    public void handle(ChargeCard command) {}

    @CommandHandler
    public void handle(TwoBudgets command) {}

    @CommandHandler
    public void handle(BadValues command) {}

    @CommandHandler
    public void handle(OneAttemptWithBackoff command) {}
  }

  private final AnnotationScanner scanner = new ReflectiveAnnotationScanner();

  private List<String> errors(Class<?> command) {
    return scanner.validateAll(List.of(command, Handlers.class)).modelErrors();
  }

  @Test
  @DisplayName("a valid budget passes, with no limit on its total backoff")
  void validBudget() {
    assertThat(errors(ChargeCard.class)).isEmpty();
    assertThat(errors(OneAttemptWithBackoff.class)).isEmpty();
  }

  @Test
  @DisplayName("more than one policy is rejected")
  void twoPolicies() {
    assertThat(errors(TwoBudgets.class))
        .singleElement()
        .asString()
        .contains("TwoBudgets", "R34", "at most one");
  }

  @Test
  @DisplayName("a budget on a command handled in the unit of work is rejected")
  void notOutbox() {
    assertThat(scanner.validateAll(List.of(InUnitOfWork.class)).modelErrors())
        .singleElement()
        .asString()
        .contains("InUnitOfWork", "R34", "only for outbox commands");
  }

  @Test
  @DisplayName("each R19 value check applies, one error per attribute")
  void valueChecks() {
    assertThat(errors(BadValues.class))
        .hasSize(4)
        .allSatisfy(error -> assertThat(error).contains("BadValues", "R34"))
        .anySatisfy(error -> assertThat(error).contains("maxAttempts"))
        .anySatisfy(error -> assertThat(error).contains("initialBackoffMillis"))
        .anySatisfy(error -> assertThat(error).contains("multiplier"))
        .anySatisfy(error -> assertThat(error).contains("retryOn", "StackOverflowError"));
  }
}
