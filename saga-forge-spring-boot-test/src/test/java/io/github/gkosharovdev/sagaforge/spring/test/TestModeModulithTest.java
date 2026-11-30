package io.github.gkosharovdev.sagaforge.spring.test;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStore;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.CardCharged;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.OrderService;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.Receipts;
import io.github.gkosharovdev.sagaforge.spring.test.app.order.OrderTestApp.SendReceipt;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * {@code specs/020-spring-context-tests} T022: the test mode beside Spring Modulith (spec edge
 * case, research R7a, G-020-08). With {@code saga-forge.transport.modulith-interop=true} it keeps
 * its own log, a plain listener sees a saga's recorded event inside the unit of work, and an {@code
 * ApplicationModuleListener} policy runs before the call returns only with a synchronous {@code
 * applicationTaskExecutor}.
 */
class TestModeModulithTest {

  /** Sees a saga's recorded event and the transaction it arrives in. */
  @Configuration(proxyBeanMethods = false)
  static class Watching {

    @Bean
    Watcher watcher() {
      return new Watcher();
    }
  }

  static class Watcher {

    final List<String> transactions = new CopyOnWriteArrayList<>();

    @EventListener
    void on(CardCharged event) {
      transactions.add(
          String.valueOf(TransactionSynchronizationManager.getCurrentTransactionName()));
    }
  }

  /** A policy: once a card is charged, send the receipt through the outbox. */
  @Configuration(proxyBeanMethods = false)
  @EnableAsync
  static class ReceiptPolicyConfiguration {

    @Bean
    ReceiptPolicy receiptPolicy(CommandGateway commands) {
      return new ReceiptPolicy(commands);
    }
  }

  static class ReceiptPolicy {

    private final CommandGateway commands;
    private volatile CountDownLatch gate = new CountDownLatch(0);
    private final CountDownLatch done = new CountDownLatch(1);

    ReceiptPolicy(CommandGateway commands) {
      this.commands = commands;
    }

    /** Makes the listener wait for {@code latch}; a method, since the bean is a proxy. */
    public void holdUntil(CountDownLatch latch) {
      this.gate = latch;
    }

    /** Waits for the listener's transaction to complete. */
    public boolean awaitDone() throws InterruptedException {
      return done.await(10, TimeUnit.SECONDS);
    }

    @ApplicationModuleListener
    void on(CardCharged event) throws InterruptedException {
      gate.await(10, TimeUnit.SECONDS);
      commands.send(new SendReceipt(event.orderId()));
      // the receipt is delivered once this listener's own transaction commits
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
              done.countDown();
            }
          });
    }
  }

  /** Runs {@code @Async} listeners on the calling thread. */
  @Configuration(proxyBeanMethods = false)
  static class SynchronousExecutor {

    @Bean
    SyncTaskExecutor applicationTaskExecutor() {
      return new SyncTaskExecutor();
    }
  }

  @Test
  @DisplayName("with Modulith interop set, the test mode keeps its own log")
  void keepsOwnLog() {
    try (ConfigurableApplicationContext context =
        TestApps.run(
            new Class<?>[] {OrderTestApp.class, Watching.class},
            "saga-forge.transport.modulith-interop=true")) {
      assertThat(context.getBeanNamesForType(MessageStore.class)).isEmpty();
      assertThat(
              context.getBeanNamesForType(
                  io.github.gkosharovdev.sagaforge.spring.modulith.ModulithMessageStore.class))
          .isEmpty();

      context.getBean(OrderService.class).place("m-1");

      assertThat(context.getBean(Watcher.class).transactions).containsExactly("saga-forge");
    }
  }

  @Test
  @DisplayName("a module listener on a synchronous executor has run when the call returns")
  void synchronousModuleListener() {
    try (ConfigurableApplicationContext context =
        TestApps.run(
            new Class<?>[] {
              OrderTestApp.class, ReceiptPolicyConfiguration.class, SynchronousExecutor.class
            })) {
      context.getBean(OrderService.class).place("m-2");

      assertThat(context.getBean(Receipts.class).sent()).contains("m-2");
    }
  }

  @Test
  @DisplayName("a module listener on the default executor runs after the call returns")
  void asynchronousModuleListener() throws InterruptedException {
    try (ConfigurableApplicationContext context =
        TestApps.run(new Class<?>[] {OrderTestApp.class, ReceiptPolicyConfiguration.class})) {
      ReceiptPolicy policy = context.getBean(ReceiptPolicy.class);
      CountDownLatch gate = new CountDownLatch(1);
      policy.holdUntil(gate);

      context.getBean(OrderService.class).place("m-3");

      assertThat(context.getBean(Receipts.class).sent()).doesNotContain("m-3");
      gate.countDown();
      assertThat(policy.awaitDone()).isTrue();
      assertThat(context.getBean(Receipts.class).sent()).contains("m-3");
    }
  }
}
