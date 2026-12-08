package io.github.gkosharovdev.sagaforge.jmolecules;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.core.spi.model.MessageTypes;
import java.util.List;
import org.jmolecules.architecture.cqrs.Command;
import org.jmolecules.ddd.types.Identifier;
import org.jmolecules.event.annotation.DomainEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * jMolecules' {@code @DomainEvent(namespace, name)} as a stable name
 * (specs/024-stable-message-names, booking-service SF-28 question 4): read only when the resolver
 * is made with {@link JMoleculesDomainTypeResolver#withEventNames()}; never for commands.
 */
class JMoleculesEventNamesTest {

  record BookingId(String value) implements Identifier {}

  @DomainEvent(namespace = "booking", name = "paid")
  record BookingPaid(BookingId booking) {}

  @DomainEvent(name = "booking-cancelled")
  record BookingCancelled(BookingId booking) {}

  @DomainEvent(namespace = "booking")
  record NamespaceOnly(BookingId booking) {}

  @DomainEvent
  record Unnamed(BookingId booking) {}

  @Command(namespace = "booking", name = "expire-unpaid")
  record ExpireUnpaidBooking(BookingId booking) {}

  @io.github.gkosharovdev.sagaforge.core.annotation.DomainEvent(
      aggregate = Object.class,
      name = "booking.settled")
  @DomainEvent(namespace = "booking", name = "paid-out")
  record Disagreeing(BookingId booking) {}

  private final DomainTypes withNames =
      DomainTypes.of(JMoleculesDomainTypeResolver.withEventNames());
  private final DomainTypes withoutNames = DomainTypes.of(new JMoleculesDomainTypeResolver());

  @Test
  @DisplayName("by default a jMolecules event keeps its class name, whatever it declares")
  void offByDefault() {
    assertThat(new JMoleculesDomainTypeResolver().readsEventNames()).isFalse();
    assertThat(withoutNames.messageName(BookingPaid.class)).isEqualTo(BookingPaid.class.getName());
    assertThat(withoutNames.declaredMessageName(BookingCancelled.class)).isEmpty();
  }

  @Test
  @DisplayName("opted in, namespace.name or name alone is the event's stable name")
  void eventNames() {
    assertThat(withNames.messageName(BookingPaid.class)).isEqualTo("booking.paid");
    assertThat(withNames.messageName(BookingCancelled.class)).isEqualTo("booking-cancelled");
    assertThat(withNames.messageName(NamespaceOnly.class)).isEqualTo(NamespaceOnly.class.getName());
    assertThat(withNames.messageName(Unnamed.class)).isEqualTo(Unnamed.class.getName());
    assertThat(MessageTypes.of(withNames, List.of(BookingPaid.class)).named())
        .containsEntry("booking.paid", BookingPaid.class);
  }

  @Test
  @DisplayName("a jMolecules @Command(name) is never read: commands are named by Saga Forge's")
  void commandNamesAreNotRead() {
    assertThat(withNames.messageName(ExpireUnpaidBooking.class))
        .isEqualTo(ExpireUnpaidBooking.class.getName());
  }

  @Test
  @DisplayName("two vocabularies naming one event differently is a conflict (R30)")
  void disagreeingNames() {
    assertThat(withNames.conflicts(Disagreeing.class))
        .contains(
            "Disagreeing declares different names: 'booking.settled', 'booking.paid-out';"
                + " vocabularies that name a type must agree");
  }
}
