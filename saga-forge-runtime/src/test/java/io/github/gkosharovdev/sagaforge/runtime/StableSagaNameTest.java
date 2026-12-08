package io.github.gkosharovdev.sagaforge.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.annotation.Aggregate;
import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;
import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.annotation.DomainEvent;
import io.github.gkosharovdev.sagaforge.core.annotation.EndSaga;
import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaId;
import io.github.gkosharovdev.sagaforge.core.annotation.SagaStep;
import io.github.gkosharovdev.sagaforge.core.annotation.StartSaga;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.execution.harness.InMemorySagaContextStore;
import io.github.gkosharovdev.sagaforge.core.execution.harness.MapHandlerInstanceProvider;
import io.github.gkosharovdev.sagaforge.core.outcome.SagaCompleted;
import io.github.gkosharovdev.sagaforge.core.spi.SagaInstance;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.runtime.support.InMemoryTransactionBoundary;
import io.github.gkosharovdev.sagaforge.runtime.support.TestTransport;
import io.github.gkosharovdev.sagaforge.runtime.support.TransactionalInMemoryStorageProvider;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * A saga's stable name (specs/024-stable-message-names, booking-service SF-28 question 3): the
 * runtime stores it as the instance's saga type, an instance stored under the old class name is
 * resumed by a moved saga that keeps it as {@code @Saga(name)}, and an unchanged command type
 * computes the same saga-scoped {@code CommandId} as before.
 */
class StableSagaNameTest {

  @Aggregate
  static final class Booking {
    @AggregateIdentifier String bookingId;
  }

  @DomainEvent(aggregate = Booking.class)
  record BookingRequested(@AggregateIdentifier String bookingId) {}

  @DomainEvent(aggregate = Booking.class)
  record BookingPaid(@AggregateIdentifier String bookingId) {}

  @Command
  record HoldRoom(@AggregateIdentifier String bookingId) {}

  static final class Rooms {
    final List<CommandId> held = new CopyOnWriteArrayList<>();

    @CommandHandler
    public void handle(HoldRoom command, CommandId id) {
      held.add(id);
    }
  }

  /** The saga as released before the move. */
  @Saga
  static class BookingSaga {
    @SagaId String sagaId;
    CommandGateway commands;

    @StartSaga
    @SagaStep(associationProperty = "bookingId")
    public void requested(BookingRequested event) {
      commands.send(new HoldRoom(event.bookingId()));
    }

    @EndSaga
    @SagaStep(associationProperty = "bookingId")
    public void paid(BookingPaid event) {}
  }

  /** The same saga after the move, named after the old class. */
  @Saga(name = "io.github.gkosharovdev.sagaforge.runtime.StableSagaNameTest$BookingSaga")
  static class MovedBookingSaga {
    @SagaId String sagaId;

    @StartSaga
    @SagaStep(associationProperty = "bookingId")
    public void requested(BookingRequested event) {}

    @EndSaga
    @SagaStep(associationProperty = "bookingId")
    public void paid(BookingPaid event) {}
  }

  /** A saga with a logical name. */
  @Saga(name = "booking.checkout")
  static class CheckoutSaga {
    @SagaId String sagaId;

    @StartSaga
    @SagaStep(associationProperty = "bookingId")
    public void requested(BookingRequested event) {}

    @EndSaga
    @SagaStep(associationProperty = "bookingId")
    public void paid(BookingPaid event) {}
  }

  @Saga(name = "booking.checkout")
  static class ClashingSaga {
    @SagaId String sagaId;

    @StartSaga
    @SagaStep(associationProperty = "bookingId")
    public void paid(BookingPaid event) {}

    @EndSaga
    @SagaStep(associationProperty = "bookingId")
    public void requested(BookingRequested event) {}
  }

  private final InMemoryTransactionBoundary boundary = new InMemoryTransactionBoundary();
  private final TransactionalInMemoryStorageProvider storage =
      new TransactionalInMemoryStorageProvider(boundary);
  private final InMemorySagaContextStore contexts = new InMemorySagaContextStore();
  private final Rooms rooms = new Rooms();
  private TestTransport transport;

  /** One release of the application over the shared storage. */
  private SagaRuntime release(Class<?>... model) {
    transport = new TestTransport();
    SagaRuntime runtime =
        SagaRuntime.builder()
            .register(model)
            .storage(storage)
            .contextStore(contexts)
            .transactions(boundary)
            .dispatcher(transport)
            .handlerInstances(new MapHandlerInstanceProvider().register(rooms))
            .build();
    runtime.start();
    transport.connect(runtime);
    return runtime;
  }

  private SagaInstance instance(String sagaId) {
    return storage.findById(sagaId).orElseThrow();
  }

  @Test
  @DisplayName(
      "an unchanged saga stores its class name and computes its commands' ids from the class name")
  void unchangedSaga() {
    SagaRuntime runtime = release(BookingSaga.class, Rooms.class);

    String sagaId = runtime.receive(new BookingRequested("b-1")).results().get(0).sagaId();

    assertThat(instance(sagaId).sagaType()).isEqualTo(BookingSaga.class.getName());
    assertThat(rooms.held)
        .containsExactly(CommandId.of(sagaId, "requested", HoldRoom.class.getName(), 1, null));
  }

  @Test
  @DisplayName(
      "an instance stored before the move is found and completed by the moved saga that keeps the"
          + " old class name as its name")
  void movedSagaResumesOldInstances() {
    String sagaId =
        release(BookingSaga.class, Rooms.class)
            .receive(new BookingRequested("b-7"))
            .results()
            .get(0)
            .sagaId();

    SagaRuntime next = release(MovedBookingSaga.class);
    var result = next.receive(new BookingPaid("b-7")).results();

    assertThat(result).singleElement().satisfies(r -> assertThat(r.sagaId()).isEqualTo(sagaId));
    assertThat(instance(sagaId).status()).isEqualTo(SagaStatus.COMPLETED);
    assertThat(instance(sagaId).sagaType()).isEqualTo(BookingSaga.class.getName());
  }

  @Test
  @DisplayName("a declared saga name is stored and carried by the outcome event")
  void declaredSagaName() {
    SagaRuntime runtime = release(CheckoutSaga.class);

    String sagaId = runtime.receive(new BookingRequested("b-9")).results().get(0).sagaId();
    runtime.receive(new BookingPaid("b-9"));

    assertThat(instance(sagaId).sagaType()).isEqualTo("booking.checkout");
    assertThat(transport.dispatched())
        .filteredOn(SagaCompleted.class::isInstance)
        .singleElement()
        .satisfies(
            event -> assertThat(((SagaCompleted) event).sagaType()).isEqualTo("booking.checkout"));
  }

  @Test
  @DisplayName("two sagas with one name fail startup, naming both (R36)")
  void duplicateSagaNamesFailStartup() {
    assertThatThrownBy(() -> release(CheckoutSaga.class, ClashingSaga.class))
        .isInstanceOf(SagaRuntimeStartupException.class)
        .hasMessageContaining("share the name 'booking.checkout' (R36)");
  }
}
