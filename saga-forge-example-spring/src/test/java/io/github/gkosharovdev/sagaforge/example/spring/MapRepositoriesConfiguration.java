package io.github.gkosharovdev.sagaforge.example.spring;

import org.springframework.context.annotation.Bean;
import org.springframework.data.keyvalue.core.KeyValueTemplate;
import org.springframework.data.keyvalue.repository.query.KeyValuePartTreeQuery;
import org.springframework.data.keyvalue.repository.query.PredicateQueryCreator;
import org.springframework.data.keyvalue.repository.support.KeyValueRepositoryFactoryBean;
import org.springframework.data.map.MapKeyValueAdapter;

/**
 * Backs {@link OrderRepository} with a Spring Data map repository for context tests without a
 * database ({@code specs/020-spring-context-tests} research R13). The application replaces its own
 * repositories; Saga Forge's test mode replaces only Saga Forge's storage.
 *
 * <p>The repository is declared through its factory bean rather than through
 * {@code @EnableMapRepositories}: with Spring Data JDBC also on the class path, Spring Data's
 * strict repository mode leaves a repository of a {@code @Table} entity to the JDBC module, so the
 * map module would not claim it.
 *
 * <p>Not a {@code @Configuration}: the application's component scan covers this package, so the
 * context test passes it as a source and the container tests never see it.
 */
public class MapRepositoriesConfiguration {

  /**
   * A repository factory bean, so Spring Data's {@code Repositories} lists it, as Saga Forge needs.
   */
  @Bean
  static KeyValueRepositoryFactoryBean<OrderRepository, Order, String> orderRepository() {
    KeyValueRepositoryFactoryBean<OrderRepository, Order, String> factory =
        new KeyValueRepositoryFactoryBean<>(OrderRepository.class);
    KeyValueTemplate template = new UpsertingKeyValueTemplate();
    factory.setKeyValueOperations(template);
    factory.setMappingContext(template.getMappingContext());
    factory.setQueryCreator(PredicateQueryCreator.class);
    factory.setQueryType(KeyValuePartTreeQuery.class);
    return factory;
  }

  /**
   * Saves a known order in place. A map repository leaves {@code Order}'s {@code @Version} at
   * {@code null} after the first save, where Spring Data JDBC sets it, so a loaded order still
   * counts as new and a plain insert would fail with a duplicate key.
   */
  private static final class UpsertingKeyValueTemplate extends KeyValueTemplate {

    private UpsertingKeyValueTemplate() {
      super(new MapKeyValueAdapter());
    }

    @Override
    public <T> T insert(Object id, T objectToInsert) {
      return update(id, objectToInsert);
    }
  }
}
