package io.github.gkosharovdev.sagaforge.core.command;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * A command's identity follows its stable name, not its class (specs/024-stable-message-names,
 * booking-service SF-28): an unchanged type computes exactly the 021 values, and a class moved with
 * its old class name as {@code @Command(name)} computes the values it had before the move.
 */
class StableCommandNameTest {

  /** The class as it was before the move: no declared name. */
  @Command(delivery = CommandDelivery.OUTBOX)
  record LegacyExpireUnpaidBooking(String bookingId) {}

  /** The same command after the move, keeping its old class name as its name. */
  @Command(
      delivery = CommandDelivery.OUTBOX,
      name =
          "io.github.gkosharovdev.sagaforge.core.command.StableCommandNameTest$LegacyExpireUnpaidBooking")
  record MovedExpireUnpaidBooking(String bookingId) {}

  /** A command with a logical name. */
  @Command(name = "booking.expire-unpaid")
  record NamedExpireUnpaidBooking(String bookingId) {}

  private static final IdempotencyKey KEY = IdempotencyKey.of("booking", "b-7");

  /** The 021 formula, hashing the class name, as released before 024. */
  private static String keyedBefore024(String commandType, IdempotencyKey key) {
    ByteArrayOutputStream name = new ByteArrayOutputStream();
    name.write(0xFF);
    name.writeBytes("sagaforge-keyed".getBytes(StandardCharsets.US_ASCII));
    name.writeBytes(commandType.getBytes(StandardCharsets.UTF_8));
    name.write(0);
    for (String part : key.parts()) {
      byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
      name.writeBytes(Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII));
      name.write(':');
      name.writeBytes(bytes);
    }
    return UUID.nameUUIDFromBytes(name.toByteArray()).toString();
  }

  @Test
  @DisplayName("an unchanged command computes the same CommandId and ScheduledCommandId as before")
  void unchangedTypeKeepsItsIds() {
    String className = LegacyExpireUnpaidBooking.class.getName();

    CommandId keyed = CommandId.keyed(LegacyExpireUnpaidBooking.class, KEY);

    assertThat(keyed.value()).isEqualTo(keyedBefore024(className, KEY));
    assertThat(keyed.commandType()).isEqualTo(className);
    assertThat(ScheduledCommandId.of(LegacyExpireUnpaidBooking.class, KEY).value())
        .isEqualTo(keyedBefore024(className, KEY));
    assertThat(DomainTypes.builtIn().messageName(LegacyExpireUnpaidBooking.class))
        .isEqualTo(className);
  }

  @Test
  @DisplayName("a moved command that keeps its old class name as its name keeps its ids")
  void movedTypeKeepsItsIds() {
    CommandId before = CommandId.keyed(LegacyExpireUnpaidBooking.class, KEY);
    CommandId after = CommandId.keyed(MovedExpireUnpaidBooking.class, KEY);

    assertThat(after).isEqualTo(before);
    assertThat(after.commandType()).isEqualTo(LegacyExpireUnpaidBooking.class.getName());
    assertThat(ScheduledCommandId.of(MovedExpireUnpaidBooking.class, KEY))
        .isEqualTo(ScheduledCommandId.of(LegacyExpireUnpaidBooking.class, KEY));
    assertThat(after.inStep("saga-1", "expire", 1).value()).isEqualTo(before.value());
  }

  @Test
  @DisplayName("a declared name is what the keyed identity hashes and carries")
  void declaredNameIsHashed() {
    CommandId keyed = CommandId.keyed(NamedExpireUnpaidBooking.class, KEY);

    assertThat(keyed.commandType()).isEqualTo("booking.expire-unpaid");
    assertThat(keyed.value()).isEqualTo(keyedBefore024("booking.expire-unpaid", KEY));
    assertThat(keyed.value())
        .isNotEqualTo(keyedBefore024(NamedExpireUnpaidBooking.class.getName(), KEY));
  }
}
