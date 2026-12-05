package io.github.gkosharovdev.sagaforge.spring.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.spring.SagaForgeConfigurationException;
import io.github.gkosharovdev.sagaforge.spring.support.StarterRunner;
import java.util.concurrent.atomic.AtomicInteger;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * A handler bean behind an interface-based (JDK) proxy fails startup; a class-based proxy starts
 * and its advice runs (specs/022-outbox-failure-policy contracts/starter-integration.md S4).
 */
class HandlerProxyStartupTest {

  @Command
  public record Notify(String orderId) {}

  /** The interface a JDK proxy exposes. */
  public interface Notifications {
    void notify(Notify command);
  }

  public static class Notifier implements Notifications {

    final AtomicInteger handled = new AtomicInteger();

    @CommandHandler
    @Override
    public void notify(Notify command) {
      handled.incrementAndGet();
    }
  }

  static final AtomicInteger ADVICE = new AtomicInteger();

  static BeanPostProcessor proxying(boolean proxyTargetClass) {
    return new BeanPostProcessor() {
      @Override
      public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (!"notifier".equals(beanName)) {
          return bean;
        }
        ProxyFactory factory = new ProxyFactory(bean);
        factory.setProxyTargetClass(proxyTargetClass);
        if (!proxyTargetClass) {
          factory.setInterfaces(Notifications.class);
        }
        factory.addAdvice(
            (MethodInterceptor)
                invocation -> {
                  ADVICE.incrementAndGet();
                  return invocation.proceed();
                });
        return factory.getProxy();
      }
    };
  }

  private ApplicationContextRunner runner(boolean proxyTargetClass) {
    return StarterRunner.withDoubles(
            StarterRunner.runner(), OverridesTest.Plain.class, Notifier.class)
        .withBean("notifier", Notifier.class, Notifier::new)
        .withBean("proxying", BeanPostProcessor.class, () -> proxying(proxyTargetClass));
  }

  @Test
  @DisplayName("S4: an interface proxy of a handler host fails startup naming bean, class, action")
  void interfaceProxy() {
    runner(false)
        .run(
            context ->
                assertThat(context.getStartupFailure())
                    .rootCause()
                    .isInstanceOf(SagaForgeConfigurationException.class)
                    .hasMessageContaining("Bean 'notifier'")
                    .hasMessageContaining(Notifier.class.getName())
                    .hasMessageContaining("interface-based proxy")
                    .hasMessageContaining(Notifications.class.getName()));
  }

  @Test
  @DisplayName("S4: a class proxy starts and its advice runs once per handling")
  void classProxy() {
    ADVICE.set(0);
    runner(true)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              context.getBean(CommandGateway.class).send(new Notify("o-1"));
              assertThat(ADVICE).hasValue(1);
            });
  }
}
