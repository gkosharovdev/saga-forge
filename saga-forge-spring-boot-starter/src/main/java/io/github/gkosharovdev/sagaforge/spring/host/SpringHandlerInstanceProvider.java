package io.github.gkosharovdev.sagaforge.spring.host;

import io.github.gkosharovdev.sagaforge.core.spi.HandlerInstanceProvider;
import io.github.gkosharovdev.sagaforge.spring.SagaForgeConfigurationException;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.config.SingletonBeanRegistry;

/**
 * Service-hosted handlers, loaders and savers run on their beans ({@code
 * specs/008-spring-boot-starter} FR-011).
 */
public final class SpringHandlerInstanceProvider implements HandlerInstanceProvider {

  private final ListableBeanFactory beanFactory;

  /** The bean name of each verified host type, checked as instances at start (022 S4). */
  private final Map<Class<?>, String> hosts = new ConcurrentHashMap<>();

  public SpringHandlerInstanceProvider(ListableBeanFactory beanFactory) {
    this.beanFactory = beanFactory;
  }

  @Override
  public Object instanceOf(Class<?> handlerType) {
    return beanFactory.getBean(handlerType);
  }

  /**
   * Fails unless exactly one bean has the host's type.
   *
   * @throws SagaForgeConfigurationException naming the class
   */
  public void verify(Class<?> hostType) {
    String[] names = beanFactory.getBeanNamesForType(hostType);
    if (names.length == 0) {
      interfaceProxyOf(hostType)
          .ifPresent(
              proxied -> {
                throw notAnInstance(hostType, proxied.getKey(), proxied.getValue());
              });
      throw new SagaForgeConfigurationException(
          hostType.getName()
              + " declares a @CommandHandler, @AggregateLoader"
              + " or @AggregateSaver method but is not a bean.",
          "Annotate it with @Component (or @Service), or declare it with a @Bean method.");
    }
    if (names.length > 1) {
      throw new SagaForgeConfigurationException(
          hostType.getName()
              + " hosts handlers but has several beans: "
              + String.join(", ", names)
              + ".",
          "Keep exactly one bean of each handler host class.");
    }
    hosts.put(hostType, names[0]);
  }

  /**
   * Fails unless the bean of each {@linkplain #verify(Class) verified} host type is an instance of
   * that type ({@code specs/022-outbox-failure-policy} contracts/starter-integration.md S4): an
   * interface-based (JDK) proxy is not, and its handlers could never be called. Call once
   * singletons exist, before the runtime starts.
   *
   * @throws SagaForgeConfigurationException naming the bean, the host class and the proxy
   */
  public void verifyInstances() {
    hosts.forEach(
        (hostType, name) -> {
          Object bean = beanFactory.getBean(name);
          if (!hostType.isInstance(bean)) {
            throw notAnInstance(hostType, name, bean);
          }
        });
  }

  /**
   * A singleton already created as an interface-based proxy whose target is {@code hostType}: such
   * a bean no longer has the host's type, so a lookup by type misses it.
   */
  private Optional<Map.Entry<String, Object>> interfaceProxyOf(Class<?> hostType) {
    if (!(beanFactory instanceof SingletonBeanRegistry singletons)) {
      return Optional.empty();
    }
    for (String name : singletons.getSingletonNames()) {
      Object bean = singletons.getSingleton(name);
      if (bean != null
          && AopUtils.isJdkDynamicProxy(bean)
          && hostType.isAssignableFrom(AopProxyUtils.ultimateTargetClass(bean))) {
        return Optional.of(Map.entry(name, bean));
      }
    }
    return Optional.empty();
  }

  private static SagaForgeConfigurationException notAnInstance(
      Class<?> hostType, String name, Object bean) {
    return new SagaForgeConfigurationException(
        "Bean '"
            + name
            + "' hosts @CommandHandler methods of "
            + hostType.getName()
            + " but is a "
            + bean.getClass().getName()
            + " (an interface-based proxy implementing "
            + Arrays.stream(bean.getClass().getInterfaces()).map(Class::getName).toList()
            + ").",
        "Use class-based proxies (spring.aop.proxy-target-class=true, Spring Boot's"
            + " default) or remove the interface-based proxy from this bean.");
  }
}
