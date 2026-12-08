package io.github.gkosharovdev.sagaforge.storage.postgres;

import static io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness.await;
import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import io.github.gkosharovdev.sagaforge.core.command.ScheduledCommandId;
import io.github.gkosharovdev.sagaforge.core.execution.harness.MapHandlerInstanceProvider;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.core.spi.model.MessageTypes;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageQuery;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.transport.inmemory.InMemoryTransport;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * booking-service SF-28 over Postgres (specs/024-stable-message-names): a command class moved to
 * another package keeps its old class name as {@code @Command(name)}. After the "deploy", the new
 * class cancels and reschedules a deadline the old class scheduled, a keyed re-send is deduplicated
 * against the old class's row, and the old row is read as the new class.
 */
@Tag("container")
class MovedCommandPostgresContainerTest {

  /** The command as released before the move. */
  @Command(delivery = CommandDelivery.OUTBOX)
  record ExpireUnpaidBooking(String bookingId) {}

  /** The same command after the move, named after the old class. */
  @Command(
      delivery = CommandDelivery.OUTBOX,
      name =
          "io.github.gkosharovdev.sagaforge.storage.postgres.MovedCommandPostgresContainerTest$ExpireUnpaidBooking")
  record MovedExpireUnpaidBooking(String bookingId) {}

  /** A command with a logical name from the start. */
  @Command(delivery = CommandDelivery.OUTBOX, name = "booking.release-hold")
  record ReleaseHold(String bookingId) {}

  /** The old release's handler. */
  static final class OldBookings {
    final List<Object> handled = new CopyOnWriteArrayList<>();

    @CommandHandler
    public void handle(ExpireUnpaidBooking command) {
      handled.add(command);
    }
  }

  /** The new release's handlers. */
  static final class NewBookings {
    final List<Object> handled = new CopyOnWriteArrayList<>();

    @CommandHandler
    public void handle(MovedExpireUnpaidBooking command) {
      handled.add(command);
    }

    @CommandHandler
    public void handle(ReleaseHold command) {
      handled.add(command);
    }
  }

  private static final Duration WAIT = Duration.ofSeconds(15);
  private static final IdempotencyKey KEY = IdempotencyKey.of("booking", "b-7");
  private static final String OLD_NAME = ExpireUnpaidBooking.class.getName();

  /** One release of the application: its own pool, store, transport and runtime. */
  private static final class Release implements AutoCloseable {
    final HikariDataSource dataSource = PostgresTestSupport.newPooledDataSource(10);
    final JdbcTransactionBoundary boundary = new JdbcTransactionBoundary(dataSource);
    final PostgresMessageStore store;
    final InMemoryTransport transport;
    final SagaRuntime runtime;

    Release(Object handlers, Class<?>... model) {
      store =
          new PostgresMessageStore(
              dataSource,
              boundary,
              getClass().getClassLoader(),
              MessageTypes.of(DomainTypes.builtIn(), List.of(model)));
      transport =
          InMemoryTransport.builder()
              .messageStore(store)
              .transactions(boundary)
              .settings(TransportHarness.FAST)
              .build();
      runtime =
          SagaRuntime.builder()
              .register(model)
              .storage(new PostgresStorageProvider(dataSource, boundary))
              .contextStore(new PostgresSagaContextStore(dataSource))
              .transactions(boundary)
              .dispatcher(transport.dispatcher())
              .outbox(transport.outbox())
              .handlerInstances(new MapHandlerInstanceProvider().register(handlers))
              .build();
      runtime.start();
    }

    Release start() {
      transport.start(runtime, runtime.commandReceiver());
      return this;
    }

    List<StoredMessage> rows() {
      return store.query(MessageQuery.builder().limit(MessageQuery.MAX_LIMIT).build());
    }

    @Override
    public void close() {
      transport.stop(Duration.ofSeconds(5));
      dataSource.close();
    }
  }

  private final OldBookings oldBookings = new OldBookings();
  private final NewBookings newBookings = new NewBookings();
  private Release current;

  @BeforeEach
  void resetDatabase() {
    PostgresTestSupport.reset();
  }

  @AfterEach
  void close() {
    if (current != null) {
      current.close();
    }
  }

  private Release oldRelease() {
    current = new Release(oldBookings, OldBookings.class, ExpireUnpaidBooking.class);
    return current;
  }

  /** Stops the running release and starts the new one on the same database. */
  private Release deployNewRelease() {
    current.close();
    current =
        new Release(
            newBookings, NewBookings.class, MovedExpireUnpaidBooking.class, ReleaseHold.class);
    return current;
  }

  @Test
  @DisplayName(
      "SF-28 (1): after the move, the new class cancels the deadline the old one scheduled")
  void cancelAfterTheMove() throws InterruptedException {
    oldRelease()
        .runtime
        .commandGateway()
        .schedule(new ExpireUnpaidBooking("b-7"), Instant.now().plusSeconds(1), KEY);

    Release next = deployNewRelease().start();
    boolean cancelled =
        next.runtime
            .commandGateway()
            .cancel(ScheduledCommandId.of(MovedExpireUnpaidBooking.class, KEY));
    Thread.sleep(1_500);

    assertThat(cancelled).isTrue();
    assertThat(next.rows())
        .singleElement()
        .satisfies(
            row -> {
              assertThat(row.payloadType()).isEqualTo(OLD_NAME);
              assertThat(row.status()).isEqualTo(MessageStatus.CANCELLED);
            });
    assertThat(newBookings.handled).isEmpty();
  }

  @Test
  @DisplayName(
      "SF-28 (1): after the move, the new class reschedules the old deadline, which is read and"
          + " handled as the new class")
  void rescheduleAfterTheMove() {
    oldRelease()
        .runtime
        .commandGateway()
        .schedule(new ExpireUnpaidBooking("b-7"), Instant.now().plus(Duration.ofHours(1)), KEY);

    Release next = deployNewRelease().start();
    boolean rescheduled =
        next.runtime
            .commandGateway()
            .reschedule(
                ScheduledCommandId.of(MovedExpireUnpaidBooking.class, KEY),
                Instant.now().minusSeconds(1));
    await(() -> !newBookings.handled.isEmpty(), WAIT, "the moved command to be handled");

    assertThat(rescheduled).isTrue();
    assertThat(newBookings.handled).containsExactly(new MovedExpireUnpaidBooking("b-7"));
    assertThat(oldBookings.handled).isEmpty();
  }

  @Test
  @DisplayName("SF-28 (2): a keyed re-send after the move is deduplicated against the old row")
  void keyedResendAfterTheMove() {
    oldRelease().runtime.commandGateway().send(new ExpireUnpaidBooking("b-7"), KEY);

    Release next = deployNewRelease();
    next.runtime.commandGateway().send(new MovedExpireUnpaidBooking("b-7"), KEY);
    next.start();
    await(() -> !newBookings.handled.isEmpty(), WAIT, "the command to be handled");
    await(
        () -> next.rows().stream().allMatch(row -> row.status() == MessageStatus.CONSUMED),
        WAIT,
        "the row to be consumed");

    assertThat(next.rows())
        .singleElement()
        .extracting(StoredMessage::payloadType)
        .isEqualTo(OLD_NAME);
    assertThat(newBookings.handled).containsExactly(new MovedExpireUnpaidBooking("b-7"));
  }

  @Test
  @DisplayName("a declared name is stored as the payload type and read back through the registry")
  void declaredName() {
    Release release = deployNewReleaseFromScratch().start();
    release.runtime.commandGateway().send(new ReleaseHold("b-7"), KEY);
    await(() -> !newBookings.handled.isEmpty(), WAIT, "the command to be handled");

    assertThat(release.rows())
        .singleElement()
        .satisfies(
            row -> {
              assertThat(row.payloadType()).isEqualTo("booking.release-hold");
              assertThat(row.commandId().commandType()).isEqualTo("booking.release-hold");
            });
    assertThat(newBookings.handled).containsExactly(new ReleaseHold("b-7"));
  }

  private Release deployNewReleaseFromScratch() {
    current =
        new Release(
            newBookings, NewBookings.class, MovedExpireUnpaidBooking.class, ReleaseHold.class);
    return current;
  }
}
