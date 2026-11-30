package io.github.gkosharovdev.sagaforge.spring.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.OrderService;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.Payments;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.Receipts;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.BeanNotOfRequiredTypeException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * {@code specs/020-spring-context-tests} T044 (research R7a, FR-019a): command handler beans behind
 * Spring proxies in the test mode.
 *
 * <ul>
 *   <li>A class (CGLIB) proxy: the advice runs once per handling, for an immediate and for an
 *       outbox command.
 *   <li>An {@code @Transactional} handler method joins the transaction the unit of work opened.
 *   <li>An interface (JDK) proxy: startup accepts it, and the first handling fails with Spring's
 *       {@code BeanNotOfRequiredTypeException}, which names the bean and the handler class, since
 *       the handler bean is looked up by its class (memory.md G-ADOPT-11). Production wiring looks
 *       handler beans up the same way.
 * </ul>
 */
class TestModeHandlerProxyTest {

  /** Counts each call of a {@code @CommandHandler} method, per bean. */
  static final Map<String, AtomicInteger> ADVICE = new ConcurrentHashMap<>();

  /** Wraps the named beans in a {@code ProxyFactory} proxy with a counting interceptor. */
  static BeanPostProcessor proxying(Set<String> beanNames, boolean proxyTargetClass) {
    return new BeanPostProcessor() {
      @Override
      public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (!beanNames.contains(beanName)) {
          return bean;
        }
        ProxyFactory factory = new ProxyFactory(bean);
        factory.setProxyTargetClass(proxyTargetClass);
        if (!proxyTargetClass) {
          factory.setInterfaces(bean.getClass().getInterfaces());
        }
        factory.addAdvice(
            (MethodInterceptor)
                invocation -> {
                  if (AnnotatedElementUtils.hasAnnotation(
                      bean.getClass()
                          .getMethod(
                              invocation.getMethod().getName(),
                              invocation.getMethod().getParameterTypes()),
                      CommandHandler.class)) {
                    ADVICE.computeIfAbsent(beanName, name -> new AtomicInteger()).incrementAndGet();
                  }
                  return invocation.proceed();
                });
        return factory.getProxy();
      }
    };
  }

  @Configuration(proxyBeanMethods = false)
  static class ClassProxies {
    @Bean
    static BeanPostProcessor classProxies() {
      return proxying(Set.of("orderTestApp.Payments", "orderTestApp.Receipts"), true);
    }
  }

  @Command
  public record Stamp(String orderId) {}

  /** A transactional handler: records the transaction it ran in. */
  public static class Stamper {

    final List<String> transactions = new CopyOnWriteArrayList<>();

    @Transactional
    @CommandHandler
    public void stamp(Stamp command) {
      transactions.add(
          String.valueOf(TransactionSynchronizationManager.getCurrentTransactionName()));
    }

    public List<String> transactions() {
      return List.copyOf(transactions);
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class Stamping {
    @Bean
    Stamper stamper() {
      return new Stamper();
    }
  }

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

  @Configuration(proxyBeanMethods = false)
  static class InterfaceProxies {

    @Bean
    Notifier notifier() {
      return new Notifier();
    }

    @Bean
    static BeanPostProcessor interfaceProxies() {
      return proxying(Set.of("notifier"), false);
    }
  }

  @Test
  @DisplayName("a class proxy's advice runs once per handling, immediate and outbox")
  void classProxy() {
    ADVICE.clear();
    try (ConfigurableApplicationContext context =
        TestApps.run(new Class<?>[] {OrderTestApp.class, ClassProxies.class})) {
      assertThat(context.getBean(Payments.class).getClass().getName()).contains("$$");

      context.getBean(OrderService.class).place("x-1");
      context.getBean(OrderService.class).sendReceipt("x-1", () -> {});

      assertThat(ADVICE.get("orderTestApp.Payments")).hasValue(1);
      assertThat(ADVICE.get("orderTestApp.Receipts")).hasValue(1);
      assertThat(context.getBean(Receipts.class).sent()).contains("x-1");
    }
  }

  @Test
  @DisplayName("an @Transactional handler joins the unit of work's transaction")
  void transactionalHandler() {
    try (ConfigurableApplicationContext context =
        TestApps.run(new Class<?>[] {OrderTestApp.class, Stamping.class})) {
      context.getBean(CommandGateway.class).send(new Stamp("x-2"));

      assertThat(context.getBean(Stamper.class).transactions()).containsExactly("saga-forge");
    }
  }

  @Test
  @DisplayName("an interface proxy starts, and its first handling fails naming the bean")
  void interfaceProxy() {
    ADVICE.clear();
    try (ConfigurableApplicationContext context =
        TestApps.run(new Class<?>[] {OrderTestApp.class, InterfaceProxies.class})) {
      CommandGateway commands = context.getBean(CommandGateway.class);

      assertThatThrownBy(() -> commands.send(new Notify("x-3")))
          .isInstanceOf(BeanNotOfRequiredTypeException.class)
          .hasMessageContaining("'notifier'")
          .hasMessageContaining(Notifier.class.getName());
      assertThat(ADVICE).doesNotContainKey("notifier");
    }
  }
}
