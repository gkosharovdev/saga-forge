package io.github.gkosharovdev.sagaforge.spring.test;

import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;

/**
 * Resets Saga Forge's in-memory state before every test method whose context runs the test mode
 * (FR-016): instances, context values, messages, recordings and ids are cleared and the clock is
 * set back to its start. Contexts without the test mode are left alone.
 */
final class SagaStateResetTestExecutionListener extends AbstractTestExecutionListener {

  @Override
  public int getOrder() {
    return DependencyInjectionTestExecutionListener.ORDER + 1;
  }

  @Override
  public void beforeTestMethod(TestContext testContext) {
    ApplicationContext context = testContext.getApplicationContext();
    if (SagaForgeTestMode.isActive(context)) {
      SagaForgeTestMode.fixture(context).reset();
    }
  }
}
