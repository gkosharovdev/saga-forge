package io.github.gkosharovdev.sagaforge.spring.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.spi.HandlingReport;
import io.github.gkosharovdev.sagaforge.core.spi.SagaHandlingResult;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.spring.fixtures.order.OrderEvents.OrderCreatedEvent;
import io.github.gkosharovdev.sagaforge.spring.support.StarterRunner;
import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.annotation.Order;

/**
 * {@code specs/020-spring-context-tests} contracts/starter-customizer.md: {@link
 * SagaRuntimeCustomizer} beans adjust the assembled runtime, in order.
 */
class SagaRuntimeCustomizerTest {

  private final ApplicationContextRunner runner =
      StarterRunner.withDoubles(StarterRunner.runner(), OverridesTest.Plain.class);

  @Test
  @DisplayName("customizers apply in @Order order; the later one's setting wins")
  void appliedInOrder() {
    runner
        .withBean("second", SagaRuntimeCustomizer.class, () -> new LaterPrefix("second-"))
        .withBean("first", SagaRuntimeCustomizer.class, () -> new Prefix("first-"))
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(startedSagaId(context.getBean(SagaRuntime.class))).isEqualTo("second-1");
            });
  }

  @Test
  @DisplayName("without a customizer the runtime is assembled as before")
  void noCustomizer() {
    runner.run(
        context -> {
          assertThat(context).hasNotFailed();
          assertThat(startedSagaId(context.getBean(SagaRuntime.class))).doesNotStartWith("second-");
        });
  }

  @Test
  @DisplayName("a throwing customizer fails startup")
  void throwingCustomizerFailsStartup() {
    runner
        .withBean(
            SagaRuntimeCustomizer.class,
            () ->
                builder -> {
                  throw new IllegalStateException("customizer refused");
                })
        .run(
            context ->
                assertThat(context.getStartupFailure())
                    .rootCause()
                    .hasMessage("customizer refused"));
  }

  private static String startedSagaId(SagaRuntime runtime) {
    HandlingReport report = runtime.receive(new OrderCreatedEvent("o-1", new BigDecimal("10")));
    return report.results().stream().map(SagaHandlingResult::sagaId).findFirst().orElseThrow();
  }

  @Order(1)
  static class Prefix implements SagaRuntimeCustomizer {

    private final String prefix;
    private final AtomicInteger ids = new AtomicInteger();

    Prefix(String prefix) {
      this.prefix = prefix;
    }

    @Override
    public void customize(SagaRuntime.Builder builder) {
      builder.sagaIds(() -> prefix + ids.incrementAndGet());
    }
  }

  @Order(2)
  static final class LaterPrefix extends Prefix {

    LaterPrefix(String prefix) {
      super(prefix);
    }
  }
}
