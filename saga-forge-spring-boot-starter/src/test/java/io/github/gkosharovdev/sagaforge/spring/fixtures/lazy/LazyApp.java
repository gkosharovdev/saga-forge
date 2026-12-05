package io.github.gkosharovdev.sagaforge.spring.fixtures.lazy;

import com.zaxxer.hikari.HikariDataSource;
import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.spring.StarterPostgres;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * An application whose outbox command handler waits, before its first statement, as a remote call
 * would ({@code specs/022-outbox-failure-policy} S7, research R11, G-ADOPT-17). With {@code
 * lazy=true} the application's {@code DataSource} is a {@link LazyConnectionDataSourceProxy} over
 * the Hikari pool.
 */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
public class LazyApp {

  /** Handled by the relay after the sender commits. */
  @Command(delivery = CommandDelivery.OUTBOX)
  public record NotifyPartner(String orderId) {}

  /** A service handler that calls nothing but waits for the test, like a slow remote call. */
  public static class PartnerClient {

    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    @CommandHandler
    public void notifyPartner(NotifyPartner command) throws InterruptedException {
      entered.countDown();
      if (!release.await(30, TimeUnit.SECONDS)) {
        throw new IllegalStateException("never released");
      }
    }

    public boolean awaitEntered() throws InterruptedException {
      return entered.await(10, TimeUnit.SECONDS);
    }

    public void release() {
      release.countDown();
    }
  }

  @Bean(destroyMethod = "close")
  HikariDataSource pool() {
    HikariDataSource pool = new HikariDataSource();
    pool.setJdbcUrl(StarterPostgres.jdbcUrl());
    pool.setUsername(StarterPostgres.username());
    pool.setPassword(StarterPostgres.password());
    pool.setMaximumPoolSize(4);
    pool.setPoolName("lazy-probe");
    return pool;
  }

  @Bean
  @Primary
  DataSource dataSource(HikariDataSource pool, @Value("${lazy:false}") boolean lazy) {
    return lazy ? new LazyConnectionDataSourceProxy(pool) : pool;
  }

  @Bean
  PlatformTransactionManager transactionManager(DataSource dataSource) {
    return new DataSourceTransactionManager(dataSource);
  }

  @Bean
  PartnerClient partnerClient() {
    return new PartnerClient();
  }
}
