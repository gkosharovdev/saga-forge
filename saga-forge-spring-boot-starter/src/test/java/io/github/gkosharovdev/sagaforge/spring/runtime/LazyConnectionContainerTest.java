package io.github.gkosharovdev.sagaforge.spring.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.spring.fixtures.lazy.LazyApp;
import io.github.gkosharovdev.sagaforge.spring.fixtures.lazy.LazyApp.NotifyPartner;
import io.github.gkosharovdev.sagaforge.spring.fixtures.lazy.LazyApp.PartnerClient;
import io.github.gkosharovdev.sagaforge.spring.support.StarterApp;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What an outbox command handler's transaction holds while the handler waits before its first
 * statement, as during a remote call ({@code specs/022-outbox-failure-policy} S7, research R11,
 * G-ADOPT-17). Each case samples the pool and {@code pg_stat_activity} several times while the
 * handler waits and keeps the smallest value, so a short leadership renewal is not counted.
 */
@Tag("container")
class LazyConnectionContainerTest {

  private static final int SAMPLES = 8;

  /** The smallest number of pool connections in use and of backends idle in a transaction. */
  private record Held(int activeConnections, int idleInTransaction) {}

  private static Held whileHandlerWaits(boolean lazy) throws Exception {
    try (ConfigurableApplicationContext context =
        StarterApp.run(LazyApp.class, "lazy=" + lazy, "saga-forge.recovery.enabled=false")) {
      PartnerClient client = context.getBean(PartnerClient.class);
      HikariDataSource pool = context.getBean(HikariDataSource.class);
      new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
          .executeWithoutResult(
              status -> context.getBean(CommandGateway.class).send(new NotifyPartner("o-1")));
      assertThat(client.awaitEntered()).as("the handler was called").isTrue();
      try {
        int active = Integer.MAX_VALUE;
        int idle = Integer.MAX_VALUE;
        for (int i = 0; i < SAMPLES; i++) {
          active = Math.min(active, pool.getHikariPoolMXBean().getActiveConnections());
          idle = Math.min(idle, idleInTransaction());
          Thread.sleep(40);
        }
        return new Held(active, idle);
      } finally {
        client.release();
      }
    }
  }

  private static int idleInTransaction() {
    return StarterApp.jdbc()
        .queryForObject(
            "SELECT count(*) FROM pg_stat_activity"
                + " WHERE datname = current_database() AND state = 'idle in transaction'"
                + " AND pid <> pg_backend_pid()",
            Integer.class);
  }

  @Test
  @DisplayName(
      "a pooled DataSource: the handler's transaction pins a pool connection while it waits, but"
          + " the driver has not opened a database transaction yet")
  void pooledHoldsAConnection() throws Exception {
    Held held = whileHandlerWaits(false);

    assertThat(held.activeConnections()).isGreaterThanOrEqualTo(1);
    // pgjdbc sends BEGIN with the first statement, so the backend is "idle", not "idle in
    // transaction": no lock or snapshot is held, only the pool slot.
    assertThat(held.idleInTransaction()).isZero();
  }

  @Test
  @DisplayName(
      "a LazyConnectionDataSourceProxy: a service handler holds no connection before its first"
          + " statement")
  void lazyHoldsNone() throws Exception {
    Held held = whileHandlerWaits(true);

    assertThat(held.activeConnections()).isZero();
    assertThat(held.idleInTransaction()).isZero();
  }
}
