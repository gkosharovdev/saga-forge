package io.github.gkosharovdev.sagaforge.spring.test.app.failure;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.command.CommandFailed;
import io.github.gkosharovdev.sagaforge.core.failure.ExceptionTypeClassifier;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifier;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;

/**
 * Two outbox commands sent outside any saga whose handlers fail with unmarked exceptions: one made
 * final by {@code saga-forge.failures.final-types}, one by a {@link FailureClassifier} bean ({@code
 * specs/022-outbox-failure-policy} US5 scenario 4). A listener collects the {@link CommandFailed}
 * events.
 */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
public class FailurePolicyApp {

  /** Made final by the property. */
  public static final class PartnerRejected extends RuntimeException {
    public PartnerRejected() {
      super("partner rejected");
    }
  }

  /** Made final by the classifier bean. */
  public static final class QuotaExceeded extends RuntimeException {
    public QuotaExceeded() {
      super("quota exceeded");
    }
  }

  @Command(delivery = CommandDelivery.OUTBOX)
  public record NotifyPartner(String partnerId) {}

  @Command(delivery = CommandDelivery.OUTBOX)
  public record ReportUsage(String partnerId) {}

  /** Always fails. */
  public static class PartnerDesk {

    @CommandHandler
    public void notifyPartner(NotifyPartner command) {
      throw new PartnerRejected();
    }

    @CommandHandler
    public void reportUsage(ReportUsage command) {
      throw new QuotaExceeded();
    }
  }

  /** Collects the {@code CommandFailed} events Spring publishes. */
  public static class FailedCommands {

    private final List<CommandFailed> received = new CopyOnWriteArrayList<>();

    @EventListener
    public void on(CommandFailed failed) {
      received.add(failed);
    }

    public List<CommandFailed> received() {
      return List.copyOf(received);
    }

    public void clear() {
      received.clear();
    }
  }

  @Bean
  PartnerDesk partnerDesk() {
    return new PartnerDesk();
  }

  @Bean
  FailedCommands failedCommands() {
    return new FailedCommands();
  }

  @Bean
  FailureClassifier quotaClassifier() {
    return ExceptionTypeClassifier.builder().finalOn(QuotaExceeded.class).build();
  }
}
