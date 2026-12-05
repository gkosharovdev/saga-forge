package io.github.gkosharovdev.sagaforge.spring.test;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.annotation.EndSaga;
import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaId;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaStep;
import io.github.gkosharovdev.sagaforge.core.annotation.StartSaga;
import io.github.gkosharovdev.sagaforge.core.spi.EventDelivery;
import io.github.gkosharovdev.sagaforge.core.spi.EventDispatcher;
import io.github.gkosharovdev.sagaforge.core.spi.EventReceiver;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingReport;
import io.github.gkosharovdev.sagaforge.core.spi.Outbox;
import io.github.gkosharovdev.sagaforge.core.spi.SagaContextStore;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.core.spi.StorageProvider;
import io.github.gkosharovdev.sagaforge.core.spi.TransactionBoundary;
import io.github.gkosharovdev.sagaforge.runtime.ImmediateDispatchOutbox;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.spring.diagnostics.SagaForgeConfigurationFailureAnalyzer;
import io.github.gkosharovdev.sagaforge.spring.diagnostics.SagaRuntimeStartupFailureAnalyzer;
import io.github.gkosharovdev.sagaforge.spring.runtime.SagaModelContributor;
import io.github.gkosharovdev.sagaforge.spring.test.app.empty.EmptyApp;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.OrderPlaced;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.OrderSaga;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.OrderService;
import io.github.gkosharovdev.sagaforge.spring.transport.EventReceiverCustomizer;
import io.github.gkosharovdev.sagaforge.storage.postgres.PostgresStorageProvider;
import io.github.gkosharovdev.sagaforge.test.InMemorySagaInfrastructure;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.DefaultResourceLoader;

/**
 * {@code specs/020-spring-context-tests} T025 (FR-007, FR-011, SC-003): wiring mistakes fail in the
 * test mode as they do in production. Of the starter's {@code MisconfigurationTest}, the cases that
 * concern neither storage nor transport are run on both wirings and must give the same failure
 * analysis: an invalid saga, a command handler host with no bean, two runtimes, and an invalid
 * property (the starter's {@code SagaForgePropertiesTest}). Production wiring here is the starter
 * with in-memory storage beans of the application's own, so storage is not at stake.
 */
class TestModeMisconfigurationTest {

  /** Lacks its {@code @SagaId} field. */
  @Saga
  public static class NoSagaId {

    @StartSaga
    @SagaStep(associationProperty = "orderId")
    public void on(OrderPlaced event) {
      // never runs
    }
  }

  @Saga
  public static class ValidSaga {

    @SagaId private String sagaId;

    @StartSaga
    @EndSaga
    @SagaStep(associationProperty = "orderId")
    public void on(OrderPlaced event) {
      // ends at once
    }
  }

  /** A command handler host with no bean. */
  public static class Handler {

    @Command
    public record Ping(String id) {}

    @CommandHandler
    public void handle(Ping ping) {
      // never runs
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class InvalidModel {
    @Bean
    SagaModelContributor model() {
      return () -> List.of(NoSagaId.class);
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class HandlerWithoutBean {
    @Bean
    SagaModelContributor model() {
      return () -> List.of(ValidSaga.class, Handler.class);
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class ValidModel {
    @Bean
    SagaModelContributor model() {
      return () -> List.of(ValidSaga.class);
    }
  }

  /** Two runtimes the application built itself, over one in-memory infrastructure. */
  @Configuration(proxyBeanMethods = false)
  static class TwoRuntimes {

    private final InMemorySagaInfrastructure infrastructure =
        InMemorySagaInfrastructure.builder().build();

    @Bean
    SagaRuntime runtimeA() {
      return runtime();
    }

    @Bean
    SagaRuntime runtimeB() {
      return runtime();
    }

    private SagaRuntime runtime() {
      SagaRuntime.Builder builder =
          SagaRuntime.builder()
              .register(ValidSaga.class)
              .storage(infrastructure.storage())
              .contextStore(infrastructure.contextStore())
              .dispatcher(infrastructure.dispatcher())
              .transactions(
                  new TestTransactionBoundary(new InMemoryTransactionManager(), infrastructure));
      infrastructure.customize(builder);
      return builder.build();
    }
  }

  /** Storage, delivery and transactions of the application's own, for production wiring. */
  @Configuration(proxyBeanMethods = false)
  static class OwnStorage {

    private final InMemorySagaInfrastructure infrastructure =
        InMemorySagaInfrastructure.builder().build();

    @Bean
    StorageProvider storage() {
      return infrastructure.storage();
    }

    @Bean
    SagaContextStore contextStore() {
      return infrastructure.contextStore();
    }

    /**
     * A dispatcher only: the loop-back transport is an {@code Outbox} too, and returning it here
     * would make a second {@code Outbox} bean beside {@link #ownOutbox}. (Since {@code
     * specs/022-outbox-failure-policy} the starter's wrapper keeps a bean's dispatcher role, so one
     * bean for both would work too; G-020-10 is closed.)
     */
    @Bean
    EventDispatcher ownDispatcher() {
      EventDispatcher transport = infrastructure.dispatcher();
      return new EventDispatcher() {
        @Override
        public void dispatch(Object domainEvent) {
          transport.dispatch(domainEvent);
        }

        @Override
        public void registerSagaType(Class<?> sagaClass) {
          transport.registerSagaType(sagaClass);
        }
      };
    }

    @Bean
    Outbox ownOutbox() {
      return infrastructure.outbox();
    }

    @Bean
    TransactionBoundary transactions() {
      return new TestTransactionBoundary(new InMemoryTransactionManager(), infrastructure);
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class StorageBean {
    @Bean
    StorageProvider applicationStorage() {
      return InMemorySagaInfrastructure.builder().build().storage();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class OutboxBean {
    @Bean
    Outbox applicationOutbox() {
      return new ImmediateDispatchOutbox(InMemorySagaInfrastructure.builder().build().dispatcher());
    }
  }

  /** Counts every delivery the receiver chain passes on. */
  @Configuration(proxyBeanMethods = false)
  static class CountingReceiver {

    static final AtomicInteger DELIVERIES = new AtomicInteger();

    @Bean
    EventReceiverCustomizer counting() {
      return receiver ->
          new EventReceiver() {
            @Override
            public HandlingReport receive(Object domainEvent) {
              DELIVERIES.incrementAndGet();
              return receiver.receive(domainEvent);
            }

            @Override
            public HandlingReport receive(Object domainEvent, String sourceSagaId) {
              DELIVERIES.incrementAndGet();
              return receiver.receive(domainEvent, sourceSagaId);
            }

            @Override
            public HandlingReport receive(EventDelivery delivery) {
              DELIVERIES.incrementAndGet();
              return receiver.receive(delivery);
            }
          };
    }
  }

  private static FailureAnalysis analysis(Throwable failure) {
    FailureAnalysis analysis = new SagaForgeConfigurationFailureAnalyzer().analyze(failure);
    return analysis != null ? analysis : new SagaRuntimeStartupFailureAnalyzer().analyze(failure);
  }

  private static Throwable failure(SpringApplicationBuilder builder) {
    try (ConfigurableApplicationContext ignored = builder.run()) {
      throw new AssertionError("the context started");
    } catch (RuntimeException failure) {
      return failure;
    }
  }

  private static FailureAnalysis inTestMode(Class<?> configuration, String... properties) {
    return analysis(
        failure(TestApps.builder(EmptyApp.class, configuration).properties(properties)));
  }

  private static FailureAnalysis inProduction(Class<?> configuration, String... properties) {
    return analysis(
        failure(
            TestApps.plain(EmptyApp.class, OwnStorage.class, configuration)
                .properties(properties)));
  }

  private static void assertSameAnalysis(Class<?> configuration, String... properties) {
    FailureAnalysis production = inProduction(configuration, properties);
    FailureAnalysis testMode = inTestMode(configuration, properties);
    assertThat(production).as("production analysis").isNotNull();
    assertThat(testMode).as("test-mode analysis").isNotNull();
    assertThat(testMode.getDescription()).isEqualTo(production.getDescription());
    assertThat(testMode.getAction()).isEqualTo(production.getAction());
  }

  @Test
  @DisplayName("an invalid saga model fails as in production")
  void invalidModel() {
    assertSameAnalysis(InvalidModel.class);
    assertThat(inTestMode(InvalidModel.class).getDescription()).contains("NoSagaId");
  }

  @Test
  @DisplayName("a handler host without a bean fails as in production")
  void handlerWithoutBean() {
    assertSameAnalysis(HandlerWithoutBean.class);
    assertThat(inTestMode(HandlerWithoutBean.class).getDescription())
        .contains(Handler.class.getName())
        .contains("is not a bean");
  }

  @Test
  @DisplayName("two runtimes fail as in production")
  void twoRuntimes() {
    assertSameAnalysis(TwoRuntimes.class);
    assertThat(inTestMode(TwoRuntimes.class).getDescription())
        .contains("runtimeA")
        .contains("runtimeB");
  }

  @Test
  @DisplayName("an invalid property fails as in production")
  void invalidProperty() {
    assertSameAnalysis(ValidModel.class, "saga-forge.runtime.max-total-retry-backoff=0s");
    assertThat(
            inTestMode(ValidModel.class, "saga-forge.runtime.max-total-retry-backoff=0s")
                .getDescription())
        .contains("saga-forge.runtime.max-total-retry-backoff");
  }

  @Test
  @DisplayName("an application StorageProvider or Outbox bean fails with the test-mode conflict")
  void applicationStorageOrOutbox() {
    for (Class<?> configuration : List.of(StorageBean.class, OutboxBean.class)) {
      FailureAnalysis analysis = inTestMode(configuration);
      assertThat(analysis.getDescription())
          .contains("The Saga Forge test mode provides in-memory storage and delivery")
          .containsAnyOf("applicationStorage", "applicationOutbox");
      assertThat(analysis.getAction()).contains("@AutoConfigureSagaForgeTest");
    }
  }

  @Test
  @DisplayName("an EventReceiverCustomizer still decorates the receiver")
  void receiverCustomizerApplied() {
    CountingReceiver.DELIVERIES.set(0);
    try (ConfigurableApplicationContext context =
        TestApps.run(new Class<?>[] {OrderTestApp.class, CountingReceiver.class})) {
      context.getBean(OrderService.class).place("r-1");

      assertThat(SagaForgeTestMode.fixture(context).instance(OrderSaga.class, "r-1").status())
          .isEqualTo(SagaStatus.COMPLETED);
      assertThat(CountingReceiver.DELIVERIES.get()).isPositive();
    }
  }

  @Test
  @DisplayName("saga-forge.storage.type=postgres is accepted; naming an absent module fails")
  void storageType() {
    try (ConfigurableApplicationContext context =
        TestApps.run(OrderTestApp.class, "saga-forge.storage.type=postgres")) {
      assertThat(context.getBean(SagaRuntime.class).isStarted()).isTrue();
    }

    FailureAnalysis absent =
        analysis(
            failure(
                TestApps.builder(OrderTestApp.class)
                    .resourceLoader(
                        new DefaultResourceLoader(
                            new FilteredClassLoader(PostgresStorageProvider.class)))
                    .properties("saga-forge.storage.type=postgres")));
    assertThat(absent.getDescription())
        .contains("saga-forge.storage.type is postgres")
        .contains("saga-forge-storage-postgres");
    assertThat(absent.getAction()).contains("Add saga-forge-storage-postgres");
  }
}
