package io.github.gkosharovdev.sagaforge.transport.inmemory;

import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifier;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifiers;
import io.github.gkosharovdev.sagaforge.core.spi.CommandReceiver;
import io.github.gkosharovdev.sagaforge.core.spi.EventDispatcher;
import io.github.gkosharovdev.sagaforge.core.spi.EventReceiver;
import io.github.gkosharovdev.sagaforge.core.spi.MetadataAccessor;
import io.github.gkosharovdev.sagaforge.core.spi.Outbox;
import io.github.gkosharovdev.sagaforge.core.spi.OutgoingMessages;
import io.github.gkosharovdev.sagaforge.core.spi.TransactionBoundary;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStore;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import io.github.gkosharovdev.sagaforge.core.telemetry.SagaTelemetrySettings;
import io.github.gkosharovdev.sagaforge.transport.inmemory.internal.LeaderElector;
import io.github.gkosharovdev.sagaforge.transport.inmemory.internal.Relay;
import io.github.gkosharovdev.sagaforge.transport.inmemory.internal.TransportInstrumentation;
import io.opentelemetry.api.OpenTelemetry;
import java.lang.System.Logger;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * An in-process transport whose messages survive a restart: a transactional outbox over a durable
 * {@link MessageStore}, and a relay that delivers committed messages in the same process ({@code
 * specs/007-in-memory-transport}, contracts/in-memory-transport.md).
 *
 * <pre>{@code
 * InMemoryTransport transport = InMemoryTransport.builder()
 *         .messageStore(messageStore)
 *         .transactions(transactionBoundary)
 *         .build();
 * SagaRuntime runtime = SagaRuntime.builder()
 *         .dispatcher(transport.dispatcher())
 *         .outbox(transport.outbox())
 *         // storage, contextStore, transactions, register(...)
 *         .build();
 * runtime.start();
 * transport.start(runtime, runtime.commandReceiver());
 * // ...
 * transport.stop(Duration.ofSeconds(30));
 * }</pre>
 *
 * <p>Delivery is at least once: a message is marked consumed only after its consumer returned. A
 * redelivered event finds its step already completed (the engine reports it as a duplicate); a
 * outbox command is marked consumed in the handler's own transaction. Several application instances
 * may share one message store: one relay is active and delivers, the others are standby and take
 * over when it stops or its leadership expires ({@code specs/013-active-standby-relay}, {@link
 * #leadership()}).
 *
 * <p>Thread-safe.
 */
public final class InMemoryTransport {

  private final Relay relay;
  private final EventDispatcher dispatcher;
  private final Outbox outbox;
  private final MessageStoreQueries queries;
  private final TransportInstrumentation instrumentation;
  private final TransportSettings settings;
  private final Clock clock;
  private AutoCloseable gauges;

  private InMemoryTransport(Builder builder) {
    this.instrumentation =
        new TransportInstrumentation(builder.openTelemetry, builder.telemetry, builder.logger);
    this.settings = builder.settings;
    this.clock = builder.clock;
    this.relay =
        new Relay(
            builder.messageStore,
            builder.transactions,
            builder.settings,
            builder.clock,
            builder.logger,
            builder.executor,
            instrumentation,
            LeaderElector.backgroundScheduling(),
            builder.domainTypes,
            builder.metadataAccessor,
            FailureClassifiers.of(builder.failureClassifiers));
    this.dispatcher = new TransportDispatcher(relay);
    this.outbox = new TransportOutbox(relay);
    this.queries =
        new MessageStoreQueries(builder.messageStore, relay, builder.clock, instrumentation);
  }

  /**
   * @return a builder; {@code messageStore} and {@code transactions} are required
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * The engine's {@code EventDispatcher}: an event published outside any unit of work is appended
   * to the store (in the host's active transaction, or in one of its own) and delivered after
   * commit.
   *
   * @return the dispatcher to pass to {@code SagaRuntime.Builder.dispatcher}
   */
  public EventDispatcher dispatcher() {
    return dispatcher;
  }

  /**
   * The engine's {@code Outbox}: {@code IN_TRANSACTION}, supports outbox commands, wakes the relay
   * after commit.
   *
   * @return the outbox to pass to {@code SagaRuntime.Builder.outbox}
   */
  public Outbox outbox() {
    return outbox;
  }

  /**
   * Starts delivering: unconsumed messages first (in per-key order), then new ones. After {@link
   * #stop(Duration)} it starts delivering again, including what the stop released.
   *
   * @param events where events go, normally the started {@code SagaRuntime}; non-null
   * @param commands where outbox commands go, normally {@code engine.commandReceiver()}; may be
   *     {@code null} if the model sends no outbox command
   * @throws IllegalStateException if already running, or a previous stop has not finished
   */
  public void start(EventReceiver events, CommandReceiver commands) {
    relay.start(events, commands);
    synchronized (this) {
      if (gauges == null) {
        gauges =
            instrumentation.gauges(
                () -> {
                  MessageStoreQueries.Status status = queries.status();
                  return new TransportInstrumentation.BacklogStatus(
                      status.counts(), status.oldestUnconsumed());
                },
                settings.pollInterval(),
                clock);
      }
    }
  }

  /**
   * Stops leasing, waits up to {@code timeout} for deliveries in progress, and releases the rest so
   * the next start delivers them (FR-020). Idempotent.
   */
  public void stop(Duration timeout) {
    if (timeout == null || timeout.isNegative()) {
      throw new IllegalArgumentException("timeout must not be null or negative");
    }
    relay.stop(timeout);
    synchronized (this) {
      if (gauges != null) {
        try {
          gauges.close();
        } catch (Exception ignored) {
          // Closing an OpenTelemetry gauge does not fail; nothing to do if it does.
        }
        gauges = null;
      }
    }
  }

  /**
   * @return whether the transport is delivering
   */
  public boolean isRunning() {
    return relay.isRunning();
  }

  /**
   * @return this transport's relay role ({@link RelayRole#ACTIVE} or {@link RelayRole#STANDBY}) and
   *     the store's leader as last seen ({@code specs/013-active-standby-relay} FR-022)
   */
  public LeadershipStatus leadership() {
    return relay.leadership();
  }

  /**
   * @return the read and redelivery operations for operators (FR-022, FR-023)
   */
  public MessageStoreQueries queries() {
    return queries;
  }

  /**
   * Registers a listener called after each event message was delivered and marked consumed, for
   * example to re-publish it on the host's own event mechanism (FR-027). A throwing listener is
   * logged and ignored.
   */
  public void onDelivered(Consumer<StoredMessage> listener) {
    relay.onDelivered(listener);
  }

  /**
   * Removes consumed messages older than the retention now; returns how many. Runs on its own
   * schedule too.
   */
  int sweepRetention() {
    return relay.sweepRetention();
  }

  /**
   * @return the identity this transport leases under
   */
  String consumerId() {
    return relay.consumerId();
  }

  private record TransportDispatcher(Relay relay) implements EventDispatcher {

    @Override
    public void dispatch(Object domainEvent) {
      relay.publish(domainEvent);
    }

    @Override
    public void registerSagaType(Class<?> sagaClass) {
      if (sagaClass == null) {
        throw new IllegalArgumentException("sagaClass must not be null");
      }
    }
  }

  private record TransportOutbox(Relay relay) implements Outbox {

    @Override
    public Timing timing() {
      return Timing.IN_TRANSACTION;
    }

    @Override
    public boolean supportsCommands() {
      return true;
    }

    @Override
    public void store(OutgoingMessages batch) {
      relay.store(batch);
    }

    @Override
    public void committed(OutgoingMessages batch) {
      relay.signal();
    }

    @Override
    public boolean supportsScheduling() {
      return relay.supportsScheduling();
    }

    @Override
    public java.util.Set<String> cancel(java.util.Collection<String> messageIds) {
      return relay.cancel(messageIds);
    }

    @Override
    public boolean reschedule(String messageId, java.time.Instant notBefore) {
      return relay.reschedule(messageId, notBefore);
    }
  }

  /** Assembles an {@link InMemoryTransport}. */
  public static final class Builder {

    private MessageStore messageStore;
    private TransactionBoundary transactions;
    private Executor executor;
    private TransportSettings settings = TransportSettings.defaults();
    private Clock clock = Clock.systemUTC();
    private Logger logger = System.getLogger("io.github.gkosharovdev.sagaforge.transport");
    private OpenTelemetry openTelemetry = OpenTelemetry.noop();
    private SagaTelemetrySettings telemetry = SagaTelemetrySettings.defaults();
    private DomainTypes domainTypes = DomainTypes.builtIn();
    private MetadataAccessor metadataAccessor = MetadataAccessor.NONE;
    private final List<FailureClassifier> failureClassifiers = new ArrayList<>();

    private Builder() {}

    /**
     * Required: the durable message store, normally in the same datastore as saga state (FR-005).
     */
    public Builder messageStore(MessageStore value) {
      this.messageStore = requireNonNull(value, "log");
      return this;
    }

    /** Required: the boundary the engine and the store share. */
    public Builder transactions(TransactionBoundary value) {
      this.transactions = requireNonNull(value, "transactions");
      return this;
    }

    /**
     * Optional: a host-managed executor for deliveries; default an internal pool of {@code workers}
     * threads.
     */
    public Builder executor(Executor value) {
      this.executor = requireNonNull(value, "executor");
      return this;
    }

    /** Optional: tuning; default {@link TransportSettings#defaults()}. */
    public Builder settings(TransportSettings value) {
      this.settings = requireNonNull(value, "settings");
      return this;
    }

    /**
     * Optional: the clock for recording, leases, backoff and retention; default UTC system clock.
     */
    public Builder clock(Clock value) {
      this.clock = requireNonNull(value, "clock");
      return this;
    }

    /**
     * Optional: where the transport logs; default {@code
     * io.github.gkosharovdev.sagaforge.transport}.
     */
    public Builder logger(Logger value) {
      this.logger = requireNonNull(value, "logger");
      return this;
    }

    /**
     * Optional: where the transport's spans and metrics go ({@code specs/010-otel-observability});
     * pass the same instance as the runtime's. The transport stores the trace context with each
     * message and continues it on delivery. Default {@link OpenTelemetry#noop()}: nothing is
     * recorded.
     */
    public Builder openTelemetry(OpenTelemetry value) {
      this.openTelemetry = requireNonNull(value, "openTelemetry");
      return this;
    }

    /** Optional: what is recorded; default {@link SagaTelemetrySettings#defaults()}. */
    public Builder telemetry(SagaTelemetrySettings value) {
      this.telemetry = requireNonNull(value, "telemetry");
      return this;
    }

    /**
     * Optional: the vocabularies of domain markers, which name the identifiers ordering keys are
     * built from ({@code specs/016-marker-spi-jmolecules}); pass the runtime's instance. Default
     * {@link DomainTypes#builtIn()}.
     */
    public Builder domainTypes(DomainTypes value) {
      this.domainTypes = requireNonNull(value, "domainTypes");
      return this;
    }

    /**
     * Optional: the process metadata accessor ({@code specs/019-process-metadata}); pass the
     * runtime's instance. The transport captures metadata for events published outside a unit of
     * work, stores each message's metadata and restores it around the message's delivery. Default
     * {@link MetadataAccessor#NONE}: messages still carry the metadata of the unit of work that
     * produced them.
     */
    public Builder metadataAccessor(MetadataAccessor value) {
      this.metadataAccessor = requireNonNull(value, "metadataAccessor");
      return this;
    }

    /**
     * Optional, repeatable: classifies a failed outbox command before the {@code
     * TransientFailure}/{@code FinalFailure} markers ({@code specs/022-outbox-failure-policy});
     * asked in call order, the first verdict wins. Pass the runtime's classifiers, so a step and a
     * command classify one failure alike. None by default.
     */
    public Builder failureClassifier(FailureClassifier value) {
      failureClassifiers.add(requireNonNull(value, "failureClassifier"));
      return this;
    }

    /** Optional: replaces every classifier given so far with {@code value}, in its order. */
    public Builder failureClassifiers(FailureClassifiers value) {
      requireNonNull(value, "failureClassifiers");
      failureClassifiers.clear();
      failureClassifiers.addAll(value.classifiers());
      return this;
    }

    /**
     * @return the transport, not yet started
     * @throws IllegalArgumentException if {@code messageStore} or {@code transactions} is missing
     */
    public InMemoryTransport build() {
      if (messageStore == null) {
        throw new IllegalArgumentException("messageStore is required");
      }
      if (transactions == null) {
        throw new IllegalArgumentException("transactions is required");
      }
      return new InMemoryTransport(this);
    }

    private static <T> T requireNonNull(T value, String name) {
      if (value == null) {
        throw new IllegalArgumentException(name + " must not be null");
      }
      return value;
    }
  }
}
