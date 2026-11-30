package io.github.gkosharovdev.sagaforge.spring.test;

import java.util.Set;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.boot.autoconfigure.AutoConfigurationImportFilter;
import org.springframework.boot.autoconfigure.AutoConfigurationMetadata;

/**
 * Leaves out the starter's storage, transport, Modulith interop and transaction auto-configurations
 * when the test mode is active (research R3), so no schema initializer, relay or {@code DataSource}
 * boundary is assembled; every other auto-configuration is kept. Classes are compared by name, so
 * the storage module need not be on the class path.
 */
final class SagaForgeTestAutoConfigurationFilter
    implements AutoConfigurationImportFilter, BeanFactoryAware {

  static final Set<String> REPLACED =
      Set.of(
          "io.github.gkosharovdev.sagaforge.spring.storage.PostgresStorageConfiguration",
          "io.github.gkosharovdev.sagaforge.spring.modulith.ModulithInteropConfiguration",
          "io.github.gkosharovdev.sagaforge.spring.transport.InMemoryTransportConfiguration",
          "io.github.gkosharovdev.sagaforge.spring.SpringTransactionConfiguration");

  private BeanFactory beanFactory;

  @Override
  public void setBeanFactory(BeanFactory beanFactory) {
    this.beanFactory = beanFactory;
  }

  @Override
  public boolean[] match(
      String[] autoConfigurationClasses, AutoConfigurationMetadata autoConfigurationMetadata) {
    boolean active = beanFactory != null && SagaForgeTestMode.isActive(beanFactory);
    boolean[] matches = new boolean[autoConfigurationClasses.length];
    for (int i = 0; i < autoConfigurationClasses.length; i++) {
      String candidate = autoConfigurationClasses[i];
      matches[i] = !(active && candidate != null && REPLACED.contains(candidate));
    }
    return matches;
  }
}
