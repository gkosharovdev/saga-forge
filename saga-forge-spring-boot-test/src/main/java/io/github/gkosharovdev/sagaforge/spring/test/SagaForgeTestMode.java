package io.github.gkosharovdev.sagaforge.spring.test;

import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The programmatic switch of the Saga Forge test mode, and the way to its {@link SagaFixture}. A
 * context started with {@link #initializer()} keeps Saga Forge's state in memory and delivers
 * synchronously; {@link AutoConfigureSagaForgeTest} applies the same initializer to a {@code
 * SpringBootTest}. No property switches the test mode on.
 *
 * <pre>{@code
 * ConfigurableApplicationContext context = new SpringApplicationBuilder(OrderApplication.class)
 *     .initializers(SagaForgeTestMode.initializer())
 *     .run();
 * SagaFixture sagas = SagaForgeTestMode.fixture(context);
 * }</pre>
 */
public final class SagaForgeTestMode {

  /** The name of the marker bean whose presence switches the test mode on. */
  public static final String BEAN_NAME = "sagaForgeTestMode";

  private SagaForgeTestMode() {}

  /**
   * @return an initializer that registers the marker bean; applying it twice is harmless
   */
  public static ApplicationContextInitializer<ConfigurableApplicationContext> initializer() {
    return MarkerInitializer.INSTANCE;
  }

  /**
   * @return the context's fixture over its saga runtime
   * @throws IllegalArgumentException if {@code context} is {@code null}
   * @throws IllegalStateException if the test mode is not active in {@code context}
   */
  public static SagaFixture fixture(ApplicationContext context) {
    if (context == null) {
      throw new IllegalArgumentException("context must not be null");
    }
    if (!isActive(context)) {
      throw new IllegalStateException(
          "the Saga Forge test mode is not active in this context; annotate the test class with"
              + " @AutoConfigureSagaForgeTest or start the context with"
              + " SagaForgeTestMode.initializer()");
    }
    return context.getBean(SagaFixture.class);
  }

  static boolean isActive(BeanFactory beanFactory) {
    return beanFactory.containsBean(BEAN_NAME);
  }

  /** The marker's type; it holds nothing. */
  static final class Marker {

    @Override
    public String toString() {
      return "Saga Forge test mode";
    }
  }

  private enum MarkerInitializer
      implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    INSTANCE;

    @Override
    public void initialize(ConfigurableApplicationContext context) {
      if (!context.getBeanFactory().containsSingleton(BEAN_NAME)) {
        context.getBeanFactory().registerSingleton(BEAN_NAME, new Marker());
      }
    }
  }
}
