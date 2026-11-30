package io.github.gkosharovdev.sagaforge.spring.fixtures.audit;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.spring.StarterPostgres;
import javax.sql.DataSource;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

/**
 * An application that sends a command outside any saga, handled at once in its own transaction, and
 * swallows the handler's failure ({@code specs/020-spring-context-tests} T043, G-ADOPT-13).
 */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
public class AuditApp {

  /** Handled at once, in the sender's transaction. */
  @Command
  public record AuditOrder(String orderId) {}

  /** A handler that always refuses. */
  public static class Auditor {

    @CommandHandler
    public void audit(AuditOrder command) {
      throw new IllegalStateException("audit refused " + command.orderId());
    }
  }

  /** Sends the command, catches its failure and returns normally. */
  public static class AuditingService {

    private final CommandGateway commands;

    public AuditingService(CommandGateway commands) {
      this.commands = commands;
    }

    @Transactional
    public void auditQuietly(String orderId) {
      try {
        commands.send(new AuditOrder(orderId));
      } catch (RuntimeException ignored) {
        // The failure is swallowed; Saga Forge's unit of work has marked the transaction all the
        // same.
      }
    }
  }

  @Bean
  DataSource dataSource() {
    return StarterPostgres.dataSource();
  }

  @Bean
  PlatformTransactionManager transactionManager(DataSource dataSource) {
    return new DataSourceTransactionManager(dataSource);
  }

  @Bean
  Auditor auditor() {
    return new Auditor();
  }

  @Bean
  AuditingService auditingService(CommandGateway commands) {
    return new AuditingService(commands);
  }
}
