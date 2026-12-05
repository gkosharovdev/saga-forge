package io.github.gkosharovdev.sagaforge.spring.test;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.spi.Outbox;
import io.github.gkosharovdev.sagaforge.core.spi.OutgoingMessages;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The decorator forwards cancel and reschedule (specs/021-sender-command-identity T040); neither
 * call touches delivery or the transaction phase.
 */
class TransactionAwareOutboxForwardingTest {

  private final List<String> calls = new ArrayList<>();

  private final Outbox delegate =
      new Outbox() {
        @Override
        public void store(OutgoingMessages batch) {}

        @Override
        public Set<String> cancel(Collection<String> messageIds) {
          calls.add("cancel " + messageIds);
          return Set.copyOf(messageIds);
        }

        @Override
        public boolean reschedule(String messageId, Instant notBefore) {
          calls.add("reschedule " + messageId + " " + notBefore);
          return true;
        }
      };

  private final TransactionAwareOutbox outbox = new TransactionAwareOutbox(delegate, null, null);

  @Test
  void forwardsReschedule() {
    Instant at = Instant.parse("2027-01-10T10:00:00Z");

    assertThat(outbox.reschedule("m-1", at)).isTrue();
    assertThat(calls).containsExactly("reschedule m-1 " + at);
  }

  @Test
  void forwardsCancel() {
    assertThat(outbox.cancel(List.of("m-1"))).containsExactly("m-1");
    assertThat(calls).containsExactly("cancel [m-1]");
  }
}
