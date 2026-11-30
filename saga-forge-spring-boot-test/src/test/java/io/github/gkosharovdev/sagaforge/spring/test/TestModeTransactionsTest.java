package io.github.gkosharovdev.sagaforge.spring.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.spi.HandlingReport;
import io.github.gkosharovdev.sagaforge.core.spi.SagaContextStore;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.OrderPlaced;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.OrderSaga;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.OrderService;
import io.github.gkosharovdev.sagaforge.test.SagaFixture;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@code specs/020-spring-context-tests} T021: Saga Forge's transactions in the test mode, over the
 * in-memory transaction manager and over an application's JDBC one (FR-008, FR-009, G-ADOPT-13,
 * G-020-05). That a rollback also restores scheduled messages is shown by {@code
 * InMemorySagaInfrastructureTest} in {@code saga-forge-test}: {@code OrderSaga} schedules none.
 */
class TestModeTransactionsTest {

  /** An application transaction manager over a data source with no database (case (b)). */
  @Configuration(proxyBeanMethods = false)
  static class JdbcTransactions {

    @Bean
    RecordingDataSource dataSource() {
      return new RecordingDataSource();
    }

    @Bean
    PlatformTransactionManager transactionManager(RecordingDataSource dataSource) {
      return new JdbcTransactionManager(dataSource);
    }
  }

  @Test
  @DisplayName("(a) a rollback restores instances, history and context values")
  void rollbackRestoresState() {
    try (ConfigurableApplicationContext context = TestApps.run(OrderTestApp.class)) {
      assertThat(context.getBean(PlatformTransactionManager.class))
          .isInstanceOf(InMemoryTransactionManager.class);
      SagaRuntime runtime = context.getBean(SagaRuntime.class);
      AtomicReference<String> sagaId = new AtomicReference<>();

      assertThatThrownBy(
              () ->
                  new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
                      .executeWithoutResult(
                          status -> {
                            HandlingReport report = runtime.receive(new OrderPlaced("t-1"));
                            sagaId.set(report.results().getFirst().sagaId());
                            assertThat(runtime.operations().find(sagaId.get())).isPresent();
                            throw new IllegalStateException("the application gives up");
                          }))
          .hasMessage("the application gives up");

      assertThat(runtime.operations().find(sagaId.get())).isEmpty();
      assertThat(runtime.operations().findByAssociation("orderId", "t-1")).isEmpty();
      assertThat(runtime.operations().history(sagaId.get())).isEmpty();
      assertThat(context.getBean(SagaContextStore.class).find(sagaId.get())).isEmpty();
    }
  }

  @Test
  @DisplayName("(b) the boundary joins an application JDBC transaction and sends no statement")
  void joinsApplicationTransactionManager() {
    try (ConfigurableApplicationContext context =
        TestApps.run(new Class<?>[] {OrderTestApp.class, JdbcTransactions.class})) {
      RecordingDataSource dataSource = context.getBean(RecordingDataSource.class);
      assertThat(context.getBeansOfType(InMemoryTransactionManager.class)).isEmpty();
      assertThat(context.getBeanNamesForType(PlatformTransactionManager.class)).hasSize(1);

      context.getBean(OrderService.class).place("b-1");

      assertThat(SagaForgeTestMode.fixture(context).instance(OrderSaga.class, "b-1").status())
          .isEqualTo(SagaStatus.COMPLETED);
      assertThat(dataSource.connections()).isPositive();
      assertThat(dataSource.statements()).isEmpty();
      assertThat(
              context.getBeanNamesForType(
                  io.github.gkosharovdev.sagaforge.spring.storage.SchemaInitializer.class))
          .isEmpty();
    }
  }

  @Test
  @DisplayName("(d) a swallowed immediate-send failure makes the commit fail, in-memory manager")
  void rollbackOnlyInMemory() {
    try (ConfigurableApplicationContext context = TestApps.run(OrderTestApp.class)) {
      assertRollbackOnly(context, "d-1");
    }
  }

  @Test
  @DisplayName("(d) a swallowed immediate-send failure makes the commit fail, JDBC manager")
  void rollbackOnlyJdbc() {
    try (ConfigurableApplicationContext context =
        TestApps.run(new Class<?>[] {OrderTestApp.class, JdbcTransactions.class})) {
      assertRollbackOnly(context, "d-2");
      assertThat(context.getBean(RecordingDataSource.class).statements()).isEmpty();
    }
  }

  private static void assertRollbackOnly(ConfigurableApplicationContext context, String orderId) {
    SagaFixture sagas = SagaForgeTestMode.fixture(context);
    SagaRuntime runtime = context.getBean(SagaRuntime.class);

    assertThatThrownBy(() -> context.getBean(OrderService.class).auditQuietly(orderId))
        .isExactlyInstanceOf(UnexpectedRollbackException.class);

    assertThat(runtime.operations().findByAssociation("orderId", orderId)).isEmpty();
    assertThatThrownBy(() -> sagas.instance(OrderSaga.class, orderId))
        .hasMessageContaining("No OrderSaga instance");
  }

  @Test
  @DisplayName("(c) concurrent transactions run one at a time; a long wait names both threads")
  void serialisedAcrossThreads() throws Exception {
    try (ConfigurableApplicationContext context = TestApps.run(OrderTestApp.class)) {
      OrderService orders = context.getBean(OrderService.class);
      SagaFixture sagas = SagaForgeTestMode.fixture(context);
      CyclicBarrier start = new CyclicBarrier(2);
      List<CompletableFuture<Void>> placing = new ArrayList<>();
      for (String orderId : List.of("c-1", "c-2")) {
        placing.add(
            CompletableFuture.runAsync(
                () -> {
                  await(start);
                  orders.place(orderId);
                }));
      }
      CompletableFuture.allOf(placing.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
      assertThat(sagas.instance(OrderSaga.class, "c-1").status()).isEqualTo(SagaStatus.COMPLETED);
      assertThat(sagas.instance(OrderSaga.class, "c-2").status()).isEqualTo(SagaStatus.COMPLETED);

      assertLongWaitFails(context);
    }
  }

  private static void assertLongWaitFails(ConfigurableApplicationContext context) throws Exception {
    SagaRuntime runtime = context.getBean(SagaRuntime.class);
    TransactionTemplate transactions =
        new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    CountDownLatch holding = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    Thread holder =
        new Thread(
            () ->
                transactions.executeWithoutResult(
                    status -> {
                      runtime.receive(new OrderPlaced("c-holder"));
                      holding.countDown();
                      awaitQuietly(release);
                    }),
            "holding-thread");
    holder.start();
    assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();

    CompletableFuture<Void> waiting = new CompletableFuture<>();
    Thread waiter =
        new Thread(
            () -> {
              try {
                transactions.executeWithoutResult(
                    status -> runtime.receive(new OrderPlaced("c-waiter")));
                waiting.complete(null);
              } catch (RuntimeException failure) {
                waiting.completeExceptionally(failure);
              }
            },
            "waiting-thread");
    waiter.start();
    try {
      assertThatThrownBy(() -> waiting.get(30, TimeUnit.SECONDS))
          .isInstanceOf(ExecutionException.class)
          .rootCause()
          .hasMessageContaining("'waiting-thread'")
          .hasMessageContaining("'holding-thread'")
          .hasMessageContaining("more than 10 s");
    } finally {
      release.countDown();
      holder.join(10_000);
      waiter.join(10_000);
    }
  }

  private static void await(CyclicBarrier barrier) {
    try {
      barrier.await(10, TimeUnit.SECONDS);
    } catch (Exception failure) {
      throw new IllegalStateException(failure);
    }
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await(30, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }
}
