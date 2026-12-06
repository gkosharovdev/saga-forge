package io.github.gkosharovdev.sagaforge.test;

import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifiers;
import io.github.gkosharovdev.sagaforge.core.spi.CommandReceiver;
import io.github.gkosharovdev.sagaforge.core.spi.EventDispatcher;
import io.github.gkosharovdev.sagaforge.core.spi.EventReceiver;
import io.github.gkosharovdev.sagaforge.core.spi.MetadataAccessor;
import io.github.gkosharovdev.sagaforge.core.spi.Outbox;
import io.github.gkosharovdev.sagaforge.core.spi.SagaContextStore;
import io.github.gkosharovdev.sagaforge.core.spi.SagaInstance;
import io.github.gkosharovdev.sagaforge.core.spi.StorageProvider;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.runtime.RecoverySettings;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The in-memory adapters of one saga test, assembled once: storage, a {@code SagaContext} store
 * with the durable value check, a loop-back outbox and dispatcher that deliver synchronously, the
 * scheduled messages of deadlines and scheduled commands, and a {@link FixtureClock}. It is for
 * integrations that assemble the runtime themselves, such as the Spring Boot test mode; tests use
 * {@link SagaFixture}.
 *
 * <p>An integration builds a {@code SagaRuntime} with {@link #storage()}, {@link #contextStore()},
 * {@link #dispatcher()}, {@link #outbox()} and a transaction boundary of its own, lets {@link
 * #customize(SagaRuntime.Builder)} set the runtime's test hooks, and drives delivery with {@link
 * #deliverPending} and {@link #deliverDue}. Its transaction boundary takes a {@link #snapshot()} or
 * a {@link #unitOfWorkSnapshot()} when a transaction begins and restores it on rollback. {@link
 * #fixture(SagaRuntime)} then gives the test the fixture's expectations over that runtime.
 *
 * <p>Thread safety: every adapter is safe for concurrent use, but a snapshot restore is not
 * isolated from other threads' writes, so an integration serialises its transactions.
 */
public final class InMemorySagaInfrastructure {

  private final Instant start;
  private final FixtureClock clock;
  private final FixtureStorage storage;
  private final FixtureContextStore contexts;
  private final ScheduledMessages scheduled;
  private final KeyedMessageIds keyedIds;
  private final AggregateStore aggregates;
  private final FixtureCommandInterceptor interceptor;
  private final LoopBackTransport transport;
  private final FailureClassifiers failureClassifiers;
  private final FixtureLogger logger;
  private final AtomicInteger sagaIds = new AtomicInteger();
  private final AtomicInteger unitOfWorkIds = new AtomicInteger();
  private final List<Participant> unitOfWorkParticipants;
  private final List<Participant> allParticipants;
  private final List<Object> initialState;
  private final AtomicBoolean fixtureCreated = new AtomicBoolean();

  private InMemorySagaInfrastructure(Builder builder) {
    this.start = builder.start;
    this.clock = new FixtureClock(start);
    this.storage = new FixtureStorage();
    this.contexts =
        new FixtureContextStore(
            builder.checkContextValues,
            sagaId -> storage.findById(sagaId).map(SagaInstance::sagaType).orElse("unknown"));
    this.scheduled = new ScheduledMessages();
    this.keyedIds = new KeyedMessageIds();
    this.logger = new FixtureLogger(System.getLogger(SagaRuntime.DEFAULT_LOGGER_NAME));
    this.aggregates =
        builder.aggregateTypes == null
            ? null
            : new AggregateStore(builder.aggregateTypes, builder.domainTypes);
    this.interceptor =
        new FixtureCommandInterceptor(builder.rules, builder.handledTypes, builder.handleAll);
    this.transport =
        new LoopBackTransport(
            builder.outboxCommandAttempts,
            builder.maxDeliveries,
            scheduled,
            keyedIds,
            logger,
            builder.metadataAccessor,
            interceptor,
            builder.failureClassifiers,
            builder.domainTypes,
            clock::advance,
            new SetAsideCommands(
                sagaId -> storage.findById(sagaId).map(SagaInstance::sagaType).orElse(null)),
            clock::instant);
    this.failureClassifiers = builder.failureClassifiers;
    List<Participant> participants = new ArrayList<>();
    participants.add(storage);
    if (aggregates != null) {
      participants.add(aggregates);
    }
    participants.add(scheduled);
    participants.add(keyedIds);
    participants.add(interceptor);
    this.unitOfWorkParticipants = List.copyOf(participants);
    participants.add(contexts);
    this.allParticipants = List.copyOf(participants);
    this.initialState = allParticipants.stream().map(Participant::snapshot).toList();
  }

  /**
   * @return a builder with the defaults: the clock at {@link FixtureClock#DEFAULT_START}, the
   *     context value check on, one attempt per outbox command, no metadata accessor, at most
   *     10,000 deliveries per drain and no aggregate store
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * @return the instances and their lifecycle history
   */
  public StorageProvider storage() {
    return storage;
  }

  /**
   * @return the {@code SagaContext} values, which reject a value durable storage cannot persist
   *     unless the check was turned off
   */
  public SagaContextStore contextStore() {
    return contexts;
  }

  /**
   * @return the dispatcher, a view of the loop-back transport: a dispatched event waits for the
   *     next {@link #deliverPending}
   */
  public EventDispatcher dispatcher() {
    return transport;
  }

  /**
   * @return the outbox, a view of the loop-back transport: {@code IN_TRANSACTION}, with commands
   *     and scheduling; a committed batch waits for the next {@link #deliverPending}
   */
  public Outbox outbox() {
    return transport;
  }

  /**
   * @return the clock the runtime should observe; it moves only when a test moves it
   */
  public FixtureClock clock() {
    return clock;
  }

  /**
   * Sets the runtime's test hooks on {@code runtime}: the command interceptor that records every
   * command, retry waits that advance {@link #clock()} instead of sleeping, the logger that keeps
   * logged exceptions for failure messages, saga ids {@code saga-1, saga-2, ...}, unit-of-work ids
   * {@code uow-1, ...}, recovery sweeps off and the {@linkplain Builder#failureClassifiers failure
   * classifiers} the outbox classifies with (022). It sets no storage, transaction or delivery
   * plug-in.
   *
   * @throws IllegalArgumentException if {@code runtime} is {@code null}
   */
  public void customize(SagaRuntime.Builder runtime) {
    if (runtime == null) {
      throw new IllegalArgumentException("runtime must not be null");
    }
    runtime
        .commandInterceptor(interceptor)
        .retryPause(clock::advance)
        .logger(logger)
        .sagaIds(() -> "saga-" + sagaIds.incrementAndGet())
        .unitOfWorkIds(() -> "uow-" + unitOfWorkIds.incrementAndGet())
        .recovery(RecoverySettings.defaults().withEnabled(false))
        .failureClassifiers(failureClassifiers);
  }

  /**
   * A snapshot of every adapter's state, {@code SagaContext} values included, for a transaction the
   * application began: its rollback discards what Saga Forge wrote in it.
   */
  public Snapshot snapshot() {
    return snapshotOf(allParticipants);
  }

  /**
   * A snapshot of every adapter's state except {@code SagaContext} values, for a transaction a unit
   * of work began: as in production, its rollback leaves the context values it wrote.
   */
  public Snapshot unitOfWorkSnapshot() {
    return snapshotOf(unitOfWorkParticipants);
  }

  /**
   * Delivers everything waiting, events to {@code events} and outbox commands to {@code commands},
   * including what the deliveries cause in turn, on the calling thread. A call on a thread that is
   * already delivering returns at once: the outer call delivers what was added.
   *
   * @throws IllegalArgumentException if an argument is {@code null}
   * @throws IllegalStateException after more deliveries than {@link Builder#maxDeliveries}, naming
   *     the last message's type
   */
  public void deliverPending(EventReceiver events, CommandReceiver commands) {
    requireReceivers(events, commands);
    transport.drain(events, commands);
  }

  /**
   * Delivers every deadline and scheduled command due at {@link #clock()}, earliest first, each
   * followed by what is pending, as {@link #deliverPending}.
   *
   * @throws IllegalArgumentException if an argument is {@code null}
   * @throws IllegalStateException after more deliveries than {@link Builder#maxDeliveries}
   */
  public void deliverDue(EventReceiver events, CommandReceiver commands) {
    requireReceivers(events, commands);
    transport.deliverDue(events, commands, clock::instant);
  }

  /**
   * @return whether {@link #deliverPending} or {@link #deliverDue} is running on this thread, so a
   *     transaction begun now belongs to a delivery
   */
  public boolean isDelivering() {
    return transport.isDraining();
  }

  /**
   * The fixture over a runtime assembled from this infrastructure and started, delivering events to
   * the runtime itself. See {@link #fixture(SagaRuntime, EventReceiver)}.
   *
   * @throws IllegalArgumentException if {@code startedRuntime} is {@code null}
   * @throws IllegalStateException if the runtime has not started, or a fixture was created already
   */
  public SagaFixture fixture(SagaRuntime startedRuntime) {
    return fixture(startedRuntime, startedRuntime);
  }

  /**
   * The fixture over a runtime assembled from this infrastructure and started, delivering events to
   * {@code events}, the runtime or a decorator of it. Every command with a handler runs. The
   * fixture's {@code givenAggregates}, {@code aggregate} and record-and-answer mode are not
   * available: an integration's own repositories and beans take their place.
   *
   * @throws IllegalArgumentException if an argument is {@code null}
   * @throws IllegalStateException if the runtime has not started, or a fixture was created already
   */
  public SagaFixture fixture(SagaRuntime startedRuntime, EventReceiver events) {
    if (startedRuntime == null || events == null) {
      throw new IllegalArgumentException("startedRuntime and events must not be null");
    }
    if (!startedRuntime.isStarted()) {
      throw new IllegalStateException("the runtime has not started; start it first");
    }
    if (!fixtureCreated.compareAndSet(false, true)) {
      throw new IllegalStateException("a fixture over this infrastructure was created already");
    }
    return SagaFixture.attached(this, startedRuntime, events);
  }

  /**
   * Clears all state: instances, history, context values, scheduled messages, aggregates, what
   * waits for delivery, recorded commands, outcome events and logged exceptions; restarts the id
   * counters at 1 and sets the clock back to its start.
   */
  public void reset() {
    for (int i = allParticipants.size() - 1; i >= 0; i--) {
      allParticipants.get(i).restore(initialState.get(i));
    }
    interceptor.clear();
    logger.clear();
    transport.clear();
    sagaIds.set(0);
    unitOfWorkIds.set(0);
    clock.set(start);
  }

  // --- package-private: the fixture's view
  // -------------------------------------------------------------------

  FixtureStorage fixtureStorage() {
    return storage;
  }

  FixtureContextStore fixtureContexts() {
    return contexts;
  }

  Optional<AggregateStore> aggregateStore() {
    return Optional.ofNullable(aggregates);
  }

  FixtureCommandInterceptor interceptor() {
    return interceptor;
  }

  LoopBackTransport transport() {
    return transport;
  }

  FixtureLogger logger() {
    return logger;
  }

  /** A snapshot of {@code participants}, restored in reverse order. */
  static Snapshot snapshotOf(List<? extends Participant> participants) {
    List<Participant> taken = List.copyOf(participants);
    List<Object> states = taken.stream().map(Participant::snapshot).toList();
    return new ParticipantSnapshot(taken, states);
  }

  private static void requireReceivers(EventReceiver events, CommandReceiver commands) {
    if (events == null || commands == null) {
      throw new IllegalArgumentException("events and commands must not be null");
    }
  }

  /**
   * The state of the infrastructure at one moment, restored at most once, as a rollback restores
   * the state at the start of its transaction.
   */
  public interface Snapshot {

    /**
     * Puts the state back as it was when the snapshot was taken.
     *
     * @throws IllegalStateException if the snapshot was restored already
     */
    void restore();
  }

  private static final class ParticipantSnapshot implements Snapshot {

    private final List<Participant> participants;
    private final List<Object> states;
    private final AtomicBoolean restored = new AtomicBoolean();

    private ParticipantSnapshot(List<Participant> participants, List<Object> states) {
      this.participants = participants;
      this.states = states;
    }

    @Override
    public void restore() {
      if (!restored.compareAndSet(false, true)) {
        throw new IllegalStateException("the snapshot was restored already");
      }
      for (int i = participants.size() - 1; i >= 0; i--) {
        participants.get(i).restore(states.get(i));
      }
    }
  }

  /**
   * The settings of one infrastructure. Setters reject an invalid argument with {@link
   * IllegalArgumentException} naming the parameter. Not thread-safe.
   */
  public static final class Builder {

    private Instant start = FixtureClock.DEFAULT_START;
    private boolean checkContextValues = true;
    private int outboxCommandAttempts = 1;
    private MetadataAccessor metadataAccessor = MetadataAccessor.NONE;
    private int maxDeliveries = LoopBackTransport.MAX_DELIVERIES;
    private Set<Class<?>> aggregateTypes;
    private DomainTypes domainTypes = DomainTypes.builtIn();
    private FailureClassifiers failureClassifiers = FailureClassifiers.none();
    private List<CommandFailureRule> rules = List.of();
    private Set<Class<?>> handledTypes = Set.of();
    private boolean handleAll = true;

    private Builder() {}

    /** Where the clock starts; default {@link FixtureClock#DEFAULT_START}. */
    public Builder startingAt(Instant start) {
      if (start == null) {
        throw new IllegalArgumentException("start must not be null");
      }
      this.start = start;
      return this;
    }

    /**
     * Whether a {@code SagaContext} value durable storage cannot persist is rejected; default
     * {@code true}.
     */
    public Builder checkContextValues(boolean check) {
      this.checkContextValues = check;
      return this;
    }

    /**
     * How many times a failing outbox command is delivered before it is given up on; default 1. A
     * failure marked {@code FinalFailure} is given up on after one attempt.
     *
     * @throws IllegalArgumentException if {@code attempts < 1}
     */
    public Builder outboxCommandAttempts(int attempts) {
      if (attempts < 1) {
        throw new IllegalArgumentException(
            "outboxCommandAttempts must be at least 1, but is " + attempts);
      }
      this.outboxCommandAttempts = attempts;
      return this;
    }

    /**
     * Captures the metadata of an event dispatched outside any unit of work; default {@link
     * MetadataAccessor#NONE}.
     */
    public Builder metadataAccessor(MetadataAccessor accessor) {
      if (accessor == null) {
        throw new IllegalArgumentException("accessor must not be null");
      }
      this.metadataAccessor = accessor;
      return this;
    }

    /**
     * The most deliveries one {@code deliverPending} makes before it fails, assuming sagas keep
     * triggering each other; default 10,000.
     *
     * @throws IllegalArgumentException if {@code maximum < 1}
     */
    public Builder maxDeliveries(int maximum) {
      if (maximum < 1) {
        throw new IllegalArgumentException("maxDeliveries must be at least 1, but is " + maximum);
      }
      this.maxDeliveries = maximum;
      return this;
    }

    /**
     * An in-memory aggregate store for {@code aggregateTypes}, which rolls back with a unit of
     * work; by default there is none.
     *
     * @throws IllegalArgumentException if an argument is {@code null}
     */
    public Builder aggregates(Set<Class<?>> aggregateTypes, DomainTypes domainTypes) {
      if (aggregateTypes == null || domainTypes == null) {
        throw new IllegalArgumentException("aggregateTypes and domainTypes must not be null");
      }
      this.aggregateTypes = Set.copyOf(aggregateTypes);
      this.domainTypes = domainTypes;
      return this;
    }

    /**
     * How a failing outbox command is classified, and, through {@link #customize}, a step's failure
     * ({@code specs/022-outbox-failure-policy}); default {@link FailureClassifiers#none()}: the
     * markers only. Pass the application's composition so that tests classify as production.
     *
     * @throws IllegalArgumentException if {@code classifiers} is {@code null}
     */
    public Builder failureClassifiers(FailureClassifiers classifiers) {
      if (classifiers == null) {
        throw new IllegalArgumentException("classifiers must not be null");
      }
      this.failureClassifiers = classifiers;
      return this;
    }

    /**
     * The vocabularies that find an outbox command's declared retry budget ({@code
     * specs/022-outbox-failure-policy}); default {@link DomainTypes#builtIn()}. {@link #aggregates}
     * sets it too.
     *
     * @throws IllegalArgumentException if {@code domainTypes} is {@code null}
     */
    public Builder domainTypes(DomainTypes domainTypes) {
      if (domainTypes == null) {
        throw new IllegalArgumentException("domainTypes must not be null");
      }
      this.domainTypes = domainTypes;
      return this;
    }

    /** The fixture's failure rules, and the command types whose handlers run (no others do). */
    Builder commandHandling(List<CommandFailureRule> rules, Set<Class<?>> handledTypes) {
      this.rules = List.copyOf(rules);
      this.handledTypes = Set.copyOf(handledTypes);
      this.handleAll = false;
      return this;
    }

    /**
     * @return the infrastructure, empty
     */
    public InMemorySagaInfrastructure build() {
      return new InMemorySagaInfrastructure(this);
    }
  }
}
