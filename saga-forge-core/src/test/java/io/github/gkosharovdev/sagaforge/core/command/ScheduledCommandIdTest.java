package io.github.gkosharovdev.sagaforge.core.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** {@code ScheduledCommandId} (specs/017-saga-deadlines, specs/021-sender-command-identity). */
class ScheduledCommandIdTest {

  static final class Reminder {}

  @Test
  void ofTypeAndKeyIsTheKeyedValue() {
    IdempotencyKey key = IdempotencyKey.of("booking-7", "2027-01-10");

    assertThat(ScheduledCommandId.of(Reminder.class, key).value())
        .isEqualTo(CommandId.keyed(Reminder.class, key).value());
    assertThat(ScheduledCommandId.of(Reminder.class, key))
        .isEqualTo(ScheduledCommandId.of(Reminder.class, key));
  }

  @Test
  void blankValueIsRejected() {
    assertThatThrownBy(() -> new ScheduledCommandId(" "))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
