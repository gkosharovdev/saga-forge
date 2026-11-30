package io.github.gkosharovdev.sagaforge.example.jmolecules;

import io.github.gkosharovdev.sagaforge.example.jmolecules.application.OrderRepository;
import io.github.gkosharovdev.sagaforge.example.jmolecules.domain.Order;
import io.github.gkosharovdev.sagaforge.example.jmolecules.domain.OrderId;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The example's {@link OrderRepository} over a map, for context tests without a database ({@code
 * specs/020-spring-context-tests} T038). The example's repository is plain JDBC, not a Spring Data
 * repository, so no map repository can stand in for it; this replaces its bean of the same name.
 * Orders are stored as restored copies, as a database row would give them back. The overrides carry
 * no {@code @AggregateLoader}/{@code @AggregateSaver}: the example's annotated methods stay the
 * only loader and saver, and dispatch to these overrides.
 */
public class InMemoryOrderRepository extends OrderRepository {

  private final Map<OrderId, Order> orders = new ConcurrentHashMap<>();

  public InMemoryOrderRepository() {
    super(null);
  }

  @Override
  public Optional<Order> findById(OrderId id) {
    return Optional.ofNullable(orders.get(id))
        .map(order -> Order.restore(order.getId(), order.isInStock(), order.status()));
  }

  @Override
  public Order load(OrderId id) {
    return findById(id).orElse(null);
  }

  @Override
  public void save(Order order) {
    orders.put(order.getId(), Order.restore(order.getId(), order.isInStock(), order.status()));
  }
}
