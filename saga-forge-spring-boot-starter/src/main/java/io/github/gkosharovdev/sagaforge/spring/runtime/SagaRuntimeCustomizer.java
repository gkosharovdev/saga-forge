package io.github.gkosharovdev.sagaforge.spring.runtime;

import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;

/**
 * Adjusts the {@link SagaRuntime.Builder} the starter assembles, after the starter's own settings
 * and before the runtime is built ({@code specs/020-spring-context-tests} contracts/
 * starter-customizer.md). Every bean of this type is applied in {@code @Order} order, so a later
 * one sees and may override an earlier one's settings. It follows Spring Boot's {@code *Customizer}
 * convention.
 *
 * <p>A customizer that throws fails the application's startup, as a misconfiguration does.
 */
@FunctionalInterface
public interface SagaRuntimeCustomizer {

  /**
   * Adjusts {@code builder}.
   *
   * @param builder the builder with the starter's settings applied
   */
  void customize(SagaRuntime.Builder builder);
}
