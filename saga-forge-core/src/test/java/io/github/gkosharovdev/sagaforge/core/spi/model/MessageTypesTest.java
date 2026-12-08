package io.github.gkosharovdev.sagaforge.core.spi.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.annotation.Aggregate;
import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;
import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.annotation.DomainEvent;
import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaId;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaStep;
import io.github.gkosharovdev.sagaforge.core.annotation.StartSaga;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The registry of message types by stable name (specs/024-stable-message-names). */
class MessageTypesTest {

  @Aggregate
  static final class Booking {
    @AggregateIdentifier String id;
  }

  @DomainEvent(aggregate = Booking.class, name = "booking.created")
  record BookingCreated(@AggregateIdentifier String bookingId) {}

  @DomainEvent(aggregate = Booking.class)
  record BookingPaid(@AggregateIdentifier String bookingId) {}

  @Command(name = "booking.expire-unpaid")
  record ExpireUnpaidBooking(String bookingId) {}

  @Command(name = "booking.created")
  record ClashingCommand(String bookingId) {}

  @Command(name = "booking.cancel")
  record CancelBooking(String bookingId) {}

  @Saga
  static final class BookingSaga {
    @SagaId String sagaId;

    @StartSaga
    @SagaStep(associationProperty = "bookingId")
    void on(BookingCreated event) {}
  }

  static final class Bookings {
    @CommandHandler
    void handle(ExpireUnpaidBooking command) {}
  }

  @Test
  @DisplayName("a declared name resolves to its type, any other name is loaded as a class name")
  void resolves() throws ClassNotFoundException {
    MessageTypes types =
        MessageTypes.of(DomainTypes.builtIn(), List.of(BookingSaga.class, Bookings.class));
    ClassLoader loader = getClass().getClassLoader();

    assertThat(types.named())
        .containsOnlyKeys("booking.created", "booking.expire-unpaid")
        .containsEntry("booking.created", BookingCreated.class)
        .containsEntry("booking.expire-unpaid", ExpireUnpaidBooking.class);
    assertThat(types.resolve("booking.created", loader)).isEqualTo(BookingCreated.class);
    assertThat(types.resolve(BookingPaid.class.getName(), loader)).isEqualTo(BookingPaid.class);
    assertThat(types.resolve(BookingCreated.class.getName(), loader))
        .as("a row written before the type declared its name")
        .isEqualTo(BookingCreated.class);
  }

  @Test
  @DisplayName("an unknown name names the registry in its error")
  void unknownName() {
    assertThatThrownBy(
            () -> MessageTypes.none().resolve("booking.unknown", getClass().getClassLoader()))
        .isInstanceOf(ClassNotFoundException.class)
        .hasMessageContaining("'booking.unknown'")
        .hasMessageContaining("MessageTypes");
  }

  @Test
  @DisplayName("listed message types are registered even when no saga or handler takes them")
  void listedTypes() {
    MessageTypes types = MessageTypes.of(DomainTypes.builtIn(), List.of(CancelBooking.class));

    assertThat(types.named()).containsOnlyKeys("booking.cancel");
  }

  @Test
  @DisplayName("two types with one name are refused (R36), commands and events alike")
  void duplicates() {
    assertThatThrownBy(
            () ->
                MessageTypes.of(
                    DomainTypes.builtIn(), List.of(BookingSaga.class, ClashingCommand.class)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("share the name 'booking.created'")
        .hasMessageContaining(BookingCreated.class.getName())
        .hasMessageContaining(ClashingCommand.class.getName());
  }

  @Test
  @DisplayName("without declared names nothing is registered")
  void none() {
    assertThat(MessageTypes.of(DomainTypes.builtIn(), List.of(BookingPaid.class)))
        .isSameAs(MessageTypes.none());
  }
}
