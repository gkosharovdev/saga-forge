package io.github.gkosharovdev.sagaforge.spring.failure;

import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

/**
 * Resilience4j's fail-fast rejections as transient failures ({@code
 * specs/022-outbox-failure-policy} contracts/starter-integration.md S3), when Resilience4j's
 * circuit breaker or bulkhead is on the class path and {@code
 * saga-forge.failures.resilience4j.enabled} is not {@code false}. The classifier is ordered last,
 * so the application's classifiers decide first.
 */
@AutoConfiguration
@ConditionalOnClass(FailureClassifier.class)
@Conditional(Resilience4jFailureConfiguration.OnResilience4j.class)
@ConditionalOnProperty(
    prefix = "saga-forge.failures.resilience4j",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
public class Resilience4jFailureConfiguration {

  /** Either Resilience4j module on the class path. */
  static final class OnResilience4j extends AnyNestedCondition {

    OnResilience4j() {
      super(ConfigurationPhase.REGISTER_BEAN);
    }

    @ConditionalOnClass(name = "io.github.resilience4j.circuitbreaker.CallNotPermittedException")
    static final class CircuitBreaker {}

    @ConditionalOnClass(name = "io.github.resilience4j.bulkhead.BulkheadFullException")
    static final class Bulkhead {}
  }

  @Bean
  @Order(Ordered.LOWEST_PRECEDENCE)
  public FailureClassifier sagaForgeResilience4jFailureClassifier() {
    return new Resilience4jFailureClassifier();
  }
}
