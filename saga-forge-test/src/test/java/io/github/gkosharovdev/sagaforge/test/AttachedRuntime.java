package io.github.gkosharovdev.sagaforge.test;

import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import java.util.Map;

/**
 * Assembles a runtime over an {@link InMemorySagaInfrastructure} as an integration would: the
 * infrastructure's adapters, a transaction boundary of the integration's own (here the fixture's),
 * and {@code customize}.
 */
final class AttachedRuntime {

  private AttachedRuntime() {}

  static SagaRuntime start(
      InMemorySagaInfrastructure infrastructure, Object handlerHost, Class<?>... model) {
    return start(infrastructure, builder -> {}, handlerHost, model);
  }

  /** As {@link #start}, then {@code settings} adjusts the builder after {@code customize}. */
  static SagaRuntime start(
      InMemorySagaInfrastructure infrastructure,
      java.util.function.Consumer<SagaRuntime.Builder> settings,
      Object handlerHost,
      Class<?>... model) {
    FixtureObjects objects =
        new FixtureObjects(Map.of(), Map.of(handlerHost.getClass(), handlerHost));
    SagaRuntime.Builder builder =
        SagaRuntime.builder()
            .register(model)
            .register(handlerHost.getClass())
            .storage(infrastructure.storage())
            .contextStore(infrastructure.contextStore())
            .transactions(new FixtureTransactions(infrastructure::unitOfWorkSnapshot))
            .dispatcher(infrastructure.dispatcher())
            .outbox(infrastructure.outbox())
            .handlerInstances(objects)
            .sagaObjects(objects)
            .clock(infrastructure.clock());
    infrastructure.customize(builder);
    settings.accept(builder);
    SagaRuntime runtime = builder.build();
    runtime.start();
    return runtime;
  }
}
