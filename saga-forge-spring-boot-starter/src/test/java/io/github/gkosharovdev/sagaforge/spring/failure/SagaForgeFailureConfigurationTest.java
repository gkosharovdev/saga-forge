package io.github.gkosharovdev.sagaforge.spring.failure;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.failure.ClassificationSource;
import io.github.gkosharovdev.sagaforge.core.failure.ClassifiedFailure;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifier;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifiers;
import io.github.gkosharovdev.sagaforge.core.failure.FailureVerdict;
import io.github.gkosharovdev.sagaforge.spring.SagaForgeConfigurationException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.annotation.Order;

/**
 * One {@link FailureClassifiers} bean (specs/022-outbox-failure-policy
 * contracts/starter-integration.md S1, S2): the property's type lists first, then the application's
 * classifiers in order, Resilience4j's last; bad entries fail startup.
 */
class SagaForgeFailureConfigurationTest {

  /** A rejection the domain does not mark. */
  public static class InsufficientCredit extends RuntimeException {}

  /** A transient failure the domain does not mark. */
  public static class RateLimited extends RuntimeException {}

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  Resilience4jFailureConfiguration.class, SagaForgeFailureConfiguration.class));

  @Order(2)
  static final class AllFinal implements FailureClassifier {
    @Override
    public Optional<FailureVerdict> classify(Throwable failure) {
      return Optional.of(FailureVerdict.finalBy(failure.getClass()));
    }
  }

  @Order(1)
  static final class RateLimitTransient implements FailureClassifier {
    @Override
    public Optional<FailureVerdict> classify(Throwable failure) {
      return failure instanceof RateLimited
          ? Optional.of(FailureVerdict.transientBy(RateLimited.class))
          : Optional.empty();
    }
  }

  private static ClassifiedFailure classify(
      org.springframework.context.ApplicationContext context, Throwable failure) {
    return context.getBean(FailureClassifiers.class).classify(failure);
  }

  @Test
  @DisplayName("S2: the property first, beans by @Order, Resilience4j last")
  void composition() {
    runner
        .withPropertyValues(
            "saga-forge.failures.final-types=" + InsufficientCredit.class.getName(),
            "saga-forge.failures.transient-types=" + RateLimited.class.getName())
        .withBean("allFinal", FailureClassifier.class, AllFinal::new)
        .withBean("rateLimit", FailureClassifier.class, RateLimitTransient::new)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              assertThat(context.getBean(FailureClassifiers.class).classifiers())
                  .hasSize(4)
                  .satisfies(
                      list -> {
                        assertThat(list.get(0).toString())
                            .contains(InsufficientCredit.class.getName());
                        assertThat(list.get(1)).isInstanceOf(RateLimitTransient.class);
                        assertThat(list.get(2)).isInstanceOf(AllFinal.class);
                        assertThat(list.get(3)).isInstanceOf(Resilience4jFailureClassifier.class);
                      });
              ClassifiedFailure wrapped =
                  classify(context, new IllegalStateException("proxy", new InsufficientCredit()));
              assertThat(wrapped.classification()).isEqualTo(FailureClassification.FINAL);
              assertThat(wrapped.source()).isEqualTo(ClassificationSource.CLASSIFIER);
              assertThat(classify(context, new RateLimited()).classification())
                  .isEqualTo(FailureClassification.TRANSIENT);
            });
  }

  @Test
  @DisplayName("S2: without properties or beans only Resilience4j's classifier remains")
  void defaults() {
    runner.run(
        context -> {
          assertThat(context.getBean(FailureClassifiers.class).classifiers())
              .singleElement()
              .isInstanceOf(Resilience4jFailureClassifier.class);
          assertThat(
                  classify(
                          context,
                          CallNotPermittedException.createCallNotPermittedException(
                              CircuitBreaker.ofDefaults("payments")))
                      .classification())
              .isEqualTo(FailureClassification.TRANSIENT);
        });
  }

  @Test
  @DisplayName("S2: an application FailureClassifiers bean replaces the composition")
  void applicationBean() {
    FailureClassifiers own = FailureClassifiers.of(java.util.List.of(new AllFinal()));
    runner
        .withBean(FailureClassifiers.class, () -> own)
        .run(context -> assertThat(context.getBean(FailureClassifiers.class)).isSameAs(own));
  }

  @Test
  @DisplayName("S1: an unknown class fails startup naming the entry")
  void unknownClass() {
    runner
        .withPropertyValues("saga-forge.failures.final-types=com.example.Missing")
        .run(
            context ->
                assertThat(context.getStartupFailure())
                    .rootCause()
                    .isInstanceOf(SagaForgeConfigurationException.class)
                    .hasMessageContaining("saga-forge.failures.final-types[0]")
                    .hasMessageContaining("com.example.Missing"));
  }

  @Test
  @DisplayName("S1: a non-Throwable fails startup")
  void notThrowable() {
    runner
        .withPropertyValues("saga-forge.failures.transient-types=java.lang.String")
        .run(
            context ->
                assertThat(context.getStartupFailure())
                    .rootCause()
                    .hasMessageContaining("not a Throwable"));
  }

  @Test
  @DisplayName("S1: an Error type fails startup")
  void errorType() {
    runner
        .withPropertyValues("saga-forge.failures.final-types=java.lang.OutOfMemoryError")
        .run(
            context ->
                assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("Error"));
  }

  @Test
  @DisplayName("S1: a type in both lists fails startup")
  void bothLists() {
    runner
        .withPropertyValues(
            "saga-forge.failures.final-types=" + InsufficientCredit.class.getName(),
            "saga-forge.failures.transient-types=" + InsufficientCredit.class.getName())
        .run(
            context ->
                assertThat(context.getStartupFailure())
                    .rootCause()
                    .hasMessageContaining("in both"));
  }
}
