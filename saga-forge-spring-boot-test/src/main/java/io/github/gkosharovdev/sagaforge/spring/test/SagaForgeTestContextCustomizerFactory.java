package io.github.gkosharovdev.sagaforge.spring.test;

import java.util.List;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ContextConfigurationAttributes;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.ContextCustomizerFactory;
import org.springframework.test.context.MergedContextConfiguration;
import org.springframework.test.context.TestContextAnnotationUtils;

/**
 * Reads {@link AutoConfigureSagaForgeTest} and applies {@link SagaForgeTestMode#initializer()} to
 * the test's context (research R2). The customizer is part of the context-cache key, so a context
 * with the test mode is never shared with one without it.
 */
final class SagaForgeTestContextCustomizerFactory implements ContextCustomizerFactory {

  @Override
  public ContextCustomizer createContextCustomizer(
      Class<?> testClass, List<ContextConfigurationAttributes> configAttributes) {
    return TestContextAnnotationUtils.hasAnnotation(testClass, AutoConfigureSagaForgeTest.class)
        ? new TestModeCustomizer()
        : null;
  }

  /** Registers the test-mode marker; all instances are equal, for the context cache. */
  static final class TestModeCustomizer implements ContextCustomizer {

    @Override
    public void customizeContext(
        ConfigurableApplicationContext context, MergedContextConfiguration mergedConfig) {
      SagaForgeTestMode.initializer().initialize(context);
    }

    @Override
    public boolean equals(Object other) {
      return other != null && other.getClass() == getClass();
    }

    @Override
    public int hashCode() {
      return TestModeCustomizer.class.hashCode();
    }
  }
}
