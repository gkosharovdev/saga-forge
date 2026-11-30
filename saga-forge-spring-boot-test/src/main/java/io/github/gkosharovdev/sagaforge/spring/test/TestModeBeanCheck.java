package io.github.gkosharovdev.sagaforge.spring.test;

import io.github.gkosharovdev.sagaforge.core.spi.EventDispatcher;
import io.github.gkosharovdev.sagaforge.core.spi.Outbox;
import io.github.gkosharovdev.sagaforge.core.spi.SagaContextStore;
import io.github.gkosharovdev.sagaforge.core.spi.StorageProvider;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStore;
import io.github.gkosharovdev.sagaforge.spring.SagaForgeConfigurationException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;

/**
 * Refuses an application bean that would replace the test mode's storage or delivery (FR-011,
 * research R12): with one, the context would not run on what the test mode provides. It checks the
 * bean definitions before any bean is created, so the failure names the bean rather than an
 * ambiguous injection.
 */
final class TestModeBeanCheck implements BeanFactoryPostProcessor {

  static final Set<String> OWN =
      Set.of(
          SagaForgeTestAutoConfiguration.STORAGE,
          SagaForgeTestAutoConfiguration.CONTEXT_STORE,
          SagaForgeTestAutoConfiguration.DISPATCHER,
          SagaForgeTestAutoConfiguration.OUTBOX);

  private static final List<Class<?>> REPLACED =
      List.of(
          StorageProvider.class,
          SagaContextStore.class,
          EventDispatcher.class,
          Outbox.class,
          MessageStore.class);

  @Override
  public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
    List<String> conflicts = new ArrayList<>();
    for (Class<?> type : REPLACED) {
      Arrays.stream(beanFactory.getBeanNamesForType(type, true, false))
          .filter(name -> !OWN.contains(name))
          .forEach(name -> conflicts.add(name + " (" + type.getSimpleName() + ")"));
    }
    if (!conflicts.isEmpty()) {
      throw new SagaForgeConfigurationException(
          "The Saga Forge test mode provides in-memory storage and delivery, but the application"
              + " defines "
              + String.join(", ", conflicts)
              + ".",
          "Remove those beans from the test's configuration, or run this test without"
              + " @AutoConfigureSagaForgeTest (as a container test).");
    }
  }
}
