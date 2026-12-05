package io.github.gkosharovdev.sagaforge.spring.failure;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifier;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Resilience4j's fail-fast rejections are transient (022 contracts/starter-integration.md S3). */
class Resilience4jFailureClassifierTest {

  private final Resilience4jFailureClassifier classifier = new Resilience4jFailureClassifier();

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(Resilience4jFailureConfiguration.class));

  @Test
  @DisplayName("an open breaker and a full bulkhead are transient, also when wrapped")
  void rejections() {
    CallNotPermittedException open =
        CallNotPermittedException.createCallNotPermittedException(
            CircuitBreaker.ofDefaults("payments"));
    BulkheadFullException full =
        BulkheadFullException.createBulkheadFullException(Bulkhead.ofDefaults("payments"));

    assertThat(classifier.classify(open).orElseThrow().classification())
        .isEqualTo(FailureClassification.TRANSIENT);
    assertThat(
            classifier
                .classify(new IllegalStateException("proxy", full))
                .orElseThrow()
                .decidingType())
        .isEqualTo(BulkheadFullException.class);
  }

  @Test
  @DisplayName("anything else has no verdict")
  void others() {
    assertThat(classifier.classify(new IllegalStateException("boom"))).isEmpty();
  }

  @Test
  @DisplayName("switched off by property or absent from the class path, nothing is registered")
  void conditions() {
    runner.run(context -> assertThat(context).hasSingleBean(FailureClassifier.class));
    runner
        .withPropertyValues("saga-forge.failures.resilience4j.enabled=false")
        .run(context -> assertThat(context).doesNotHaveBean(FailureClassifier.class));
    runner
        .withClassLoader(new FilteredClassLoader("io.github.resilience4j"))
        .run(context -> assertThat(context).doesNotHaveBean(FailureClassifier.class));
  }
}
