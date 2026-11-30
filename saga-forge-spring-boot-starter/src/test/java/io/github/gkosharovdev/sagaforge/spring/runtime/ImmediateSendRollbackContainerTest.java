package io.github.gkosharovdev.sagaforge.spring.runtime;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.spring.fixtures.audit.AuditApp;
import io.github.gkosharovdev.sagaforge.spring.support.StarterApp;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.transaction.UnexpectedRollbackException;

/**
 * {@code specs/020-spring-context-tests} T043 (G-ADOPT-13): on production wiring, a command sent
 * outside any saga is handled in the sender's transaction, and a failing handler marks that
 * transaction rollback-only even when the application swallows the exception, so the commit throws.
 * The test mode matches it ({@code TestModeTransactionsTest} case (d)).
 */
@Tag("container")
class ImmediateSendRollbackContainerTest {

  @Test
  @DisplayName("a swallowed failure of an immediate command makes the sender's commit fail")
  void rollbackOnly() {
    try (ConfigurableApplicationContext context = StarterApp.run(AuditApp.class)) {
      assertThatThrownBy(() -> context.getBean(AuditApp.AuditingService.class).auditQuietly("a-1"))
          .isExactlyInstanceOf(UnexpectedRollbackException.class);
    }
  }
}
