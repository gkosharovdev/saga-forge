package io.github.gkosharovdev.sagaforge.transport.inmemory;

import static io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness.await;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.gkosharovdev.sagaforge.core.annotation.AggregateIdentifier;
import io.github.gkosharovdev.sagaforge.core.annotation.Command;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandDelivery;
import io.github.gkosharovdev.sagaforge.core.annotation.CommandHandler;
import io.github.gkosharovdev.sagaforge.core.command.CommandGateway;
import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.command.IdempotencyKey;
import io.github.gkosharovdev.sagaforge.core.command.ScheduledCommandId;
import io.github.gkosharovdev.sagaforge.core.execution.harness.InMemorySagaContextStore;
import io.github.gkosharovdev.sagaforge.core.execution.harness.MapHandlerInstanceProvider;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.runtime.support.InMemoryTransactionBoundary;
import io.github.gkosharovdev.sagaforge.runtime.support.RecordingLogger;
import io.github.gkosharovdev.sagaforge.runtime.support.TransactionalInMemoryStorageProvider;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.InMemoryMessageStore;
import io.github.gkosharovdev.sagaforge.transport.inmemory.support.TransportHarness;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/**
 * Property 51 ({@code .kiro/specs/saga-forge-framework/design.md}; {@code
 * specs/021-sender-command-identity} research R13, tasks.md T048): for random sequences of keyed
 * sends, schedules, reschedules, cancels, failing deliveries (relay redeliveries) and retention
 * sweeps over two keys and two command types, the store holds at most one message per keyed id
 * while it is retained, each stored message is handled at most once, and every handling sees the
 * keyed value.
 */
class KeyedCommandProperty51Test {

  @Command(delivery = CommandDelivery.OUTBOX)
  public record Ping(@AggregateIdentifier String target) {}

  @Command(delivery = CommandDelivery.OUTBOX)
  public record Pong(@AggregateIdentifier String target) {}

  /** Handles both commands, failing while {@link #failures} is positive. */
  public static final class Handler {

    record Handling(Class<?> type, CommandId commandId) {}

    final List<Handling> handled = new CopyOnWriteArrayList<>();
    final AtomicInteger failures = new AtomicInteger();

    @CommandHandler
    public void handle(Ping command, CommandId commandId) {
      record(Ping.class, commandId);
    }

    @CommandHandler
    public void handle(Pong command, CommandId commandId) {
      record(Pong.class, commandId);
    }

    private void record(Class<?> type, CommandId commandId) {
      if (failures.getAndDecrement() > 0) {
        throw new IllegalStateException("planned failure");
      }
      handled.add(new Handling(type, commandId));
    }
  }

  enum Kind {
    SEND,
    SCHEDULE_DUE,
    SCHEDULE_LATER,
    RESCHEDULE_DUE,
    RESCHEDULE_LATER,
    CANCEL,
    FAIL_NEXT,
    SWEEP
  }

  record Op(Kind kind, Class<?> type, String key) {}

  @Provide
  Arbitrary<List<Op>> sequences() {
    Arbitrary<Op> op =
        Combinators.combine(
                Arbitraries.of(Kind.class),
                Arbitraries.of(Ping.class, Pong.class),
                Arbitraries.of("k1", "k2"))
            .as(Op::new);
    return op.list().ofMinSize(1).ofMaxSize(12);
  }

  @Property(tries = 20)
  void keyedCommandIsStoredOnceWhileRetained(@ForAll("sequences") List<Op> ops) {
    InMemoryTransactionBoundary boundary = new InMemoryTransactionBoundary();
    InMemoryMessageStore log = new InMemoryMessageStore();
    Handler handler = new Handler();
    InMemoryTransport transport =
        InMemoryTransport.builder()
            .messageStore(log)
            .transactions(boundary)
            .settings(TransportHarness.FAST)
            .logger(new RecordingLogger())
            .build();
    SagaRuntime runtime =
        SagaRuntime.builder()
            .register(Handler.class, Ping.class, Pong.class)
            .storage(new TransactionalInMemoryStorageProvider(boundary))
            .contextStore(new InMemorySagaContextStore())
            .transactions(boundary)
            .dispatcher(transport.dispatcher())
            .outbox(transport.outbox())
            .handlerInstances(new MapHandlerInstanceProvider().register(handler))
            .build();
    runtime.start();
    transport.start(runtime, runtime.commandReceiver());
    Map<String, Integer> generations = new HashMap<>();
    try {
      CommandGateway gateway = runtime.commandGateway();
      for (Op op : ops) {
        String id = CommandId.keyed(op.type(), IdempotencyKey.of(op.key())).value();
        boolean absent = log.get(id) == null;
        apply(op, gateway, handler, log);
        if (absent && log.get(id) != null) {
          generations.merge(id, 1, Integer::sum);
        }
        assertThat(log.all().stream().filter(m -> m.messageId().equals(id))).hasSizeLessThan(2);
      }
      await(() -> nothingDue(log), Duration.ofSeconds(10), "every due message to be settled");
    } finally {
      transport.stop(Duration.ofSeconds(5));
    }

    for (Handler.Handling handling : handler.handled) {
      String keyed = CommandId.keyed(handling.type(), keyOf(handling.commandId())).value();
      assertThat(handling.commandId().keyed()).isTrue();
      assertThat(handling.commandId().value()).isEqualTo(keyed);
    }
    Map<String, Integer> handlings = new HashMap<>();
    handler.handled.forEach(h -> handlings.merge(h.commandId().value(), 1, Integer::sum));
    handlings.forEach(
        (id, count) -> assertThat(count).isLessThanOrEqualTo(generations.getOrDefault(id, 0)));
  }

  /** Finds which of the two keys {@code commandId} was derived from. */
  private static IdempotencyKey keyOf(CommandId commandId) {
    for (Class<?> type : List.of(Ping.class, Pong.class)) {
      for (String key : List.of("k1", "k2")) {
        if (CommandId.keyed(type, IdempotencyKey.of(key)).value().equals(commandId.value())) {
          return IdempotencyKey.of(key);
        }
      }
    }
    throw new AssertionError("not a keyed value of this test: " + commandId);
  }

  private static void apply(
      Op op, CommandGateway gateway, Handler handler, InMemoryMessageStore log) {
    IdempotencyKey key = IdempotencyKey.of(op.key());
    Object command = op.type() == Ping.class ? new Ping("t") : new Pong("t");
    ScheduledCommandId handle = ScheduledCommandId.of(op.type(), key);
    Instant due = Instant.now().minusSeconds(1);
    Instant later = Instant.now().plus(Duration.ofHours(1));
    switch (op.kind()) {
      case SEND -> gateway.send(command, key);
      case SCHEDULE_DUE -> gateway.schedule(command, due, key);
      case SCHEDULE_LATER -> gateway.schedule(command, later, key);
      case RESCHEDULE_DUE -> gateway.reschedule(handle, due);
      case RESCHEDULE_LATER -> gateway.reschedule(handle, later);
      case CANCEL -> gateway.cancel(handle);
      case FAIL_NEXT -> handler.failures.set(1);
      case SWEEP -> log.purgeConsumed(Instant.now().plusSeconds(60), 100);
    }
  }

  /** No message that is due is still waiting for delivery. */
  private static boolean nothingDue(InMemoryMessageStore log) {
    Instant now = Instant.now();
    return log.all().stream()
        .filter(m -> m.status() == MessageStatus.UNCONSUMED)
        .map(StoredMessage::nextAttemptAt)
        .allMatch(next -> next != null && next.isAfter(now.plusSeconds(60)));
  }
}
