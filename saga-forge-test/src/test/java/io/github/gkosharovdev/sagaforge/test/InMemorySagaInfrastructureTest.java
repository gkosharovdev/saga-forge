package io.github.gkosharovdev.sagaforge.test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gkosharovdev.sagaforge.core.spi.CommandReceiver;
import io.github.gkosharovdev.sagaforge.core.spi.EventReceiver;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingReport;
import io.github.gkosharovdev.sagaforge.core.spi.SagaContextRecord;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.test.fixtures.Mailing;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@code specs/020-spring-context-tests} tasks.md T008: the infrastructure's contract. */
class InMemorySagaInfrastructureTest {

  private static final CommandReceiver NO_COMMANDS =
      delivery -> {
        throw new AssertionError("no command expected");
      };

  @Test
  @DisplayName("builder arguments are checked and name the parameter")
  void builderChecksArguments() {
    var builder = InMemorySagaInfrastructure.builder();
    assertThatThrownBy(() -> builder.startingAt(null)).hasMessageContaining("start");
    assertThatThrownBy(() -> builder.outboxCommandAttempts(0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("outboxCommandAttempts");
    assertThatThrownBy(() -> builder.maxDeliveries(0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("maxDeliveries");
    assertThatThrownBy(() -> builder.metadataAccessor(null)).hasMessageContaining("accessor");
    assertThatThrownBy(() -> builder.aggregates(null, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("aggregateTypes");
  }

  @Test
  @DisplayName("a snapshot restores instances and context values once, and only once")
  void snapshotRestoresOnce() {
    InMemorySagaInfrastructure infrastructure = InMemorySagaInfrastructure.builder().build();
    SagaRuntime runtime = start(infrastructure, new Mailing.Mailer(false));
    InMemorySagaInfrastructure.Snapshot snapshot = infrastructure.snapshot();

    runtime.receive(new Mailing.SignedUp("u-1"));
    infrastructure
        .contextStore()
        .save(new SagaContextRecord("saga-1", Map.of("k", "v"), Instant.EPOCH));
    assertThat(infrastructure.storage().findById("saga-1")).isPresent();

    snapshot.restore();

    assertThat(infrastructure.storage().findById("saga-1")).isEmpty();
    assertThat(infrastructure.contextStore().find("saga-1")).isEmpty();
    assertThatThrownBy(snapshot::restore).isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("a unit-of-work snapshot leaves context values, as a production rollback does")
  void unitOfWorkSnapshotKeepsContextValues() {
    InMemorySagaInfrastructure infrastructure = InMemorySagaInfrastructure.builder().build();
    InMemorySagaInfrastructure.Snapshot snapshot = infrastructure.unitOfWorkSnapshot();
    infrastructure
        .contextStore()
        .save(new SagaContextRecord("saga-1", Map.of("k", "v"), Instant.EPOCH));

    snapshot.restore();

    assertThat(infrastructure.contextStore().find("saga-1")).isPresent();
  }

  @Test
  @DisplayName("delivering past maxDeliveries fails naming the last message's type")
  void boundedDelivery() {
    InMemorySagaInfrastructure infrastructure =
        InMemorySagaInfrastructure.builder().maxDeliveries(2).build();
    for (int i = 0; i < 3; i++) {
      infrastructure.dispatcher().dispatch(new Mailing.SignedUp("u-" + i));
    }
    EventReceiver events = event -> new HandlingReport(event, List.of());

    assertThatThrownBy(() -> infrastructure.deliverPending(events, NO_COMMANDS))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("more than 2")
        .hasMessageContaining("last: " + Mailing.SignedUp.class.getName());
  }

  @Test
  @DisplayName("a delivery started while delivering returns at once; the outer one delivers")
  void reentrantDeliveryReturns() {
    InMemorySagaInfrastructure infrastructure = InMemorySagaInfrastructure.builder().build();
    List<Object> delivered = new ArrayList<>();
    EventReceiver[] receiver = new EventReceiver[1];
    receiver[0] =
        event -> {
          delivered.add(event);
          assertThat(infrastructure.isDelivering()).isTrue();
          if (delivered.size() == 1) {
            infrastructure.dispatcher().dispatch(new Mailing.SignedUp("u-2"));
            infrastructure.deliverPending(receiver[0], NO_COMMANDS);
            assertThat(delivered).hasSize(1);
          }
          return new HandlingReport(event, List.of());
        };
    infrastructure.dispatcher().dispatch(new Mailing.SignedUp("u-1"));

    infrastructure.deliverPending(receiver[0], NO_COMMANDS);

    assertThat(delivered).containsExactly(new Mailing.SignedUp("u-1"), new Mailing.SignedUp("u-2"));
    assertThat(infrastructure.isDelivering()).isFalse();
  }

  @Test
  @DisplayName("reset clears state and queues, restarts ids and puts the clock back")
  void resetClearsEverything() {
    Instant start = Instant.parse("2030-01-01T00:00:00Z");
    InMemorySagaInfrastructure infrastructure =
        InMemorySagaInfrastructure.builder().startingAt(start).build();
    Mailing.Mailer mailer = new Mailing.Mailer(false);
    SagaRuntime runtime = start(infrastructure, mailer);
    runtime.receive(new Mailing.SignedUp("u-1"));
    infrastructure.dispatcher().dispatch(new Mailing.SignedUp("u-2"));
    infrastructure.clock().advance(Duration.ofHours(1));

    infrastructure.reset();

    assertThat(infrastructure.storage().findById("saga-1")).isEmpty();
    assertThat(infrastructure.clock().instant()).isEqualTo(start);
    infrastructure.deliverPending(runtime, runtime.commandReceiver());
    assertThat(mailer.sent()).isEmpty();
    runtime.receive(new Mailing.SignedUp("u-3"));
    infrastructure.deliverPending(runtime, runtime.commandReceiver());
    assertThat(infrastructure.storage().findById("saga-1").orElseThrow().status())
        .isEqualTo(SagaStatus.COMPLETED);
  }

  @Test
  @DisplayName("customize sets no storage or delivery plug-in")
  void customizeSetsHooksOnly() {
    InMemorySagaInfrastructure infrastructure = InMemorySagaInfrastructure.builder().build();
    SagaRuntime.Builder builder = SagaRuntime.builder().register(Mailing.MailingSaga.class);
    infrastructure.customize(builder);

    assertThatThrownBy(builder::build).isInstanceOf(RuntimeException.class);
  }

  @Test
  @DisplayName("a fixture needs a started runtime, and only one is created")
  void fixtureOnce() {
    InMemorySagaInfrastructure infrastructure = InMemorySagaInfrastructure.builder().build();
    SagaRuntime runtime = start(infrastructure, new Mailing.Mailer(false));

    infrastructure.fixture(runtime);

    assertThatThrownBy(() -> infrastructure.fixture(runtime))
        .isInstanceOf(IllegalStateException.class);
  }

  private static SagaRuntime start(InMemorySagaInfrastructure infrastructure, Object mailer) {
    return AttachedRuntime.start(
        infrastructure, mailer, Mailing.MailingSaga.class, Mailing.Account.class);
  }
}
