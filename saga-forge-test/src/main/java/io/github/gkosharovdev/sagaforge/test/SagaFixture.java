package io.github.gkosharovdev.sagaforge.test;

import io.github.gkosharovdev.sagaforge.core.annotation.Saga;
import io.github.gkosharovdev.sagaforge.core.command.CommandFailed;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifier;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifiers;
import io.github.gkosharovdev.sagaforge.core.metadata.SagaMetadata;
import io.github.gkosharovdev.sagaforge.core.operations.MessageOperations;
import io.github.gkosharovdev.sagaforge.core.operations.SagaOperations;
import io.github.gkosharovdev.sagaforge.core.outcome.SagaOutcome;
import io.github.gkosharovdev.sagaforge.core.spi.AggregateEventSource;
import io.github.gkosharovdev.sagaforge.core.spi.EventDelivery;
import io.github.gkosharovdev.sagaforge.core.spi.EventReceiver;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingReport;
import io.github.gkosharovdev.sagaforge.core.spi.MetadataAccessor;
import io.github.gkosharovdev.sagaforge.core.spi.SagaHandlingResult;
import io.github.gkosharovdev.sagaforge.core.spi.SagaInstance;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.core.spi.model.TypeNames;
import io.github.gkosharovdev.sagaforge.core.telemetry.SagaTelemetrySettings;
import io.github.gkosharovdev.sagaforge.runtime.RecoverySettings;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntime;
import io.github.gkosharovdev.sagaforge.runtime.SagaRuntimeStartupException;
import io.opentelemetry.api.OpenTelemetry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * A given/when/then test fixture for sagas ({@code specs/009-saga-test-fixture}). It builds and
 * starts the shipped {@link SagaRuntime} over in-memory plug-ins of its own, so a test runs the
 * real saga semantics (routing by association, the saga-scoped unit of work, duplicates, retries,
 * compensation) with no database, transport or Spring context.
 *
 * <pre>{@code
 * SagaFixture fixture = SagaFixture.of(OrderProcessingSaga.class).build();
 * fixture.given(new OrderCreatedEvent("o-1", "10"))
 *        .when(new PaymentProcessedEvent("payment-1", "o-1", "10"))
 *        .expectCommands(new ReserveStockCommand("o-1"))
 *        .expectContext("paymentId", "payment-1")
 *        .expectCompletedStep("processPayment")
 *        .expectStatus(SagaStatus.RUNNING);
 * }</pre>
 *
 * <h2>Record and answer, or handler mode</h2>
 *
 * <p>By default no command handler runs: every command a step sends is recorded and counts as
 * handled, and the test answers it by publishing the resulting event (FR-011). With {@link
 * Builder#handlers(Object...)} (or {@link Builder#handleAggregates()}), the registered hosts'
 * handlers and the registered aggregates' handlers run as in production, with aggregates in an
 * in-memory store the test seeds and reads (FR-012).
 *
 * <h2>Delivery, time and identities</h2>
 *
 * <p>Events a unit of work records for other instances or saga types, and {@code @Command(delivery
 * = OUTBOX)} commands, are delivered after the commit, synchronously, before {@code given}/{@code
 * when} returns. Retry waits advance the {@link FixtureClock} instead of sleeping. Saga ids are
 * {@code saga-1}, {@code saga-2}, ... and unit-of-work ids {@code uow-1}, ..., so command
 * identities are deterministic (FR-009, FR-010).
 *
 * <p>One fixture is one scenario; fixtures share nothing, so tests may run in parallel (FR-016). A
 * fixture runs one event at a time.
 */
public final class SagaFixture {

  private static final String NOT_IN_CONTEXT = "not available in a Spring context test: ";

  private final InMemorySagaInfrastructure infrastructure;
  private final SagaRuntime runtime;
  private final EventReceiver events;
  private final FixtureClock clock;
  private final FixtureStorage storage;
  private final FixtureContextStore contexts;
  private final FixtureCommandInterceptor interceptor;
  private final LoopBackTransport transport;
  private final FixtureLogger logger;
  private final boolean attached;
  private final boolean handlerMode;
  private final Set<Class<?>> aggregateTypes;
  private final Map<String, Map<String, String>> compensations = new ConcurrentHashMap<>();
  private final boolean recoverOnTime;
  private final SagaOperations operations;
  private final MessageOperations messages;

  private SagaFixture(
      InMemorySagaInfrastructure infrastructure,
      SagaRuntime runtime,
      EventReceiver events,
      boolean attached,
      boolean handlerMode,
      Set<Class<?>> aggregateTypes,
      boolean recoverOnTime) {
    this.infrastructure = infrastructure;
    this.runtime = runtime;
    this.events = events;
    this.clock = infrastructure.clock();
    this.storage = infrastructure.fixtureStorage();
    this.contexts = infrastructure.fixtureContexts();
    this.interceptor = infrastructure.interceptor();
    this.transport = infrastructure.transport();
    this.logger = infrastructure.logger();
    this.attached = attached;
    this.handlerMode = handlerMode;
    this.aggregateTypes = aggregateTypes;
    this.recoverOnTime = recoverOnTime;
    this.operations = new FixtureOperations(runtime::operations, this::drain);
    this.messages = new FixtureMessageOperations(transport, clock::instant, this::drain);
  }

  /** The fixture over a runtime an integration assembled from {@code infrastructure}. */
  static SagaFixture attached(
      InMemorySagaInfrastructure infrastructure, SagaRuntime runtime, EventReceiver events) {
    return new SagaFixture(infrastructure, runtime, events, true, true, Set.of(), false);
  }

  /**
   * A builder over {@code modelClasses}: sagas and any other model classes (aggregates,
   * loader/saver hosts), as {@code SagaRuntime.Builder.register}.
   *
   * @throws IllegalArgumentException if a class is {@code null}
   */
  public static Builder of(Class<?>... modelClasses) {
    return new Builder().register(modelClasses);
  }

  /**
   * Publishes history: each event runs exactly as a published event, but does not count towards
   * expectations (FR-004).
   *
   * @throws SagaExpectationError if a step stored a {@code SagaContext} value durable storage
   *     cannot persist
   */
  public Given given(Object... events) {
    return new Given(this).given(events);
  }

  /**
   * Publishes history as {@link #given(Object...)}, each event delivered with {@code metadata}, as
   * a message carrying it would be ({@code specs/019-process-metadata}).
   *
   * @throws IllegalArgumentException if {@code metadata} is {@code null}
   * @throws SagaExpectationError if a step stored a {@code SagaContext} value durable storage
   *     cannot persist
   */
  public Given given(SagaMetadata metadata, Object... events) {
    return new Given(this).given(metadata, events);
  }

  /**
   * Seeds aggregates into the in-memory store (handler mode only).
   *
   * @throws IllegalStateException outside handler mode
   * @throws IllegalArgumentException for an object that is not an {@code @Aggregate} registered
   *     with the fixture
   */
  public Given givenAggregates(Object... aggregates) {
    return new Given(this).givenAggregates(aggregates);
  }

  /**
   * Publishes the event under test, with no prior history.
   *
   * @throws SagaExpectationError if a step stored a {@code SagaContext} value durable storage
   *     cannot persist
   */
  public Then when(Object event) {
    return new Then(this, publish(event), null);
  }

  /**
   * Publishes the event under test, delivered with {@code metadata}, as a message carrying it would
   * be ({@code specs/019-process-metadata}): a saga it starts keeps {@code metadata}.
   *
   * @throws IllegalArgumentException if {@code event} or {@code metadata} is {@code null}
   * @throws SagaExpectationError if a step stored a {@code SagaContext} value durable storage
   *     cannot persist
   */
  public Then when(Object event, SagaMetadata metadata) {
    return new Then(this, publish(event, metadata), null);
  }

  /**
   * Moves the clock forward by {@code duration}, then delivers every deadline and scheduled command
   * due by then, earliest first, with what they cause in turn, until none is due ({@code
   * specs/017-saga-deadlines}).
   *
   * @throws IllegalArgumentException if {@code duration} is {@code null} or negative
   * @throws SagaExpectationError if a step stored a {@code SagaContext} value durable storage
   *     cannot persist
   */
  public Then whenTimeElapses(Duration duration) {
    return new Then(this, elapse(duration), null);
  }

  /**
   * Sets the clock to {@code instant}, then delivers what is due by then, as {@link
   * #whenTimeElapses}.
   *
   * @throws IllegalArgumentException if {@code instant} is {@code null} or before the clock's
   *     current time
   * @throws SagaExpectationError if a step stored a {@code SagaContext} value durable storage
   *     cannot persist
   */
  public Then whenTimeReaches(Instant instant) {
    return new Then(this, reach(instant), null);
  }

  /**
   * The instance of {@code sagaType} with {@code associationValue} as one of its association
   * values.
   *
   * @throws SagaExpectationError if there is none, or more than one
   */
  public InstanceView instance(Class<?> sagaType, String associationValue) {
    return findInstance(sagaType, associationValue)
        .orElseThrow(
            () ->
                new SagaExpectationError(
                    "No "
                        + sagaType.getSimpleName()
                        + " instance is associated with '"
                        + associationValue
                        + "'; instances: "
                        + storage.all().stream()
                            .map(instance -> view(instance).describe())
                            .toList()));
  }

  /**
   * The aggregate of {@code type} with identifier {@code id} in the fixture's store, as last saved.
   */
  public <T> Optional<T> aggregate(Class<T> type, Object id) {
    return infrastructure
        .aggregateStore()
        .orElseThrow(
            () ->
                new IllegalStateException(
                    NOT_IN_CONTEXT
                        + "aggregate(...); read the aggregate through the application's"
                        + " repository"))
        .find(type, id);
  }

  /** The time the runtime observes; a test may {@linkplain FixtureClock#set set} or advance it. */
  public FixtureClock clock() {
    return clock;
  }

  /**
   * The runtime's operations ({@code specs/015-saga-operations}): find, list and repair instances.
   * After a repair or a recovery sweep the fixture delivers the commands and events it caused, as
   * after {@link #when}.
   */
  public SagaOperations operations() {
    return operations;
  }

  /**
   * Runs {@code repair} (an operator action through {@link #operations()}) and collects what it
   * caused, as {@link #when} does; choose the instance with {@link Then#instance}.
   *
   * @throws IllegalArgumentException if {@code repair} is {@code null}
   */
  public Then whenOperator(java.util.function.Consumer<SagaOperations> repair) {
    if (repair == null) {
      throw new IllegalArgumentException("repair must not be null");
    }
    return new Then(this, operate(repair), null);
  }

  /**
   * Operator actions on the outbox commands the fixture gave up on ({@code
   * specs/023-message-operations}): list, find, redeliver and discard them, by the rules the
   * message stores apply. Each one's id is its command id's value, as the in-memory transport
   * stores it. The fixture keeps only given-up commands, so listings show those, redelivered or
   * discarded or not; a redelivery is delivered before the call returns.
   */
  public MessageOperations messages() {
    return messages;
  }

  /**
   * Runs {@code action} (an operator action through {@link #messages()}) and collects what it
   * caused, as {@link #when} does: a redelivered command's handling, or its next give-up.
   *
   * @throws IllegalArgumentException if {@code action} is {@code null}
   */
  public Then whenMessageOperator(java.util.function.Consumer<MessageOperations> action) {
    if (action == null) {
      throw new IllegalArgumentException("action must not be null");
    }
    return new Then(this, invoke(() -> action.accept(messages)), null);
  }

  /** Every command handled in a committed unit of work so far, history included. */
  public List<RecordedCommand> commands() {
    return interceptor.committedSnapshot();
  }

  /**
   * Runs {@code action}, application code that publishes events or sends commands, and collects
   * what the deliveries it caused did, on any thread that delivers while it runs, as {@link #when}
   * does; choose the instance with {@link Then#instance}. Deliveries that commit callbacks trigger
   * on the calling thread count too.
   *
   * @throws IllegalArgumentException if {@code action} is {@code null}
   * @throws RuntimeException whatever {@code action} throws, unchanged; nothing is recorded then
   */
  public Then whenInvoking(Runnable action) {
    if (action == null) {
      throw new IllegalArgumentException("action must not be null");
    }
    return new Then(this, invoke(action), null);
  }

  /**
   * Clears every instance, context value, scheduled message, recorded command and outcome event,
   * restarts the ids at {@code saga-1} and sets the clock back to its start, so the next scenario
   * starts empty.
   */
  public synchronized void reset() {
    infrastructure.reset();
  }

  // --- package-private: used by Given and Then
  // -------------------------------------------------------------------

  synchronized EventResult publish(Object event) {
    if (event == null) {
      throw new IllegalArgumentException("event must not be null");
    }
    return record(event, () -> deliver(event));
  }

  synchronized EventResult publish(Object event, SagaMetadata metadata) {
    if (event == null) {
      throw new IllegalArgumentException("event must not be null");
    }
    if (metadata == null) {
      throw new IllegalArgumentException("metadata must not be null");
    }
    return record(event, () -> deliver(new EventDelivery(event, null, metadata)));
  }

  /** Delivers {@code event}, then what it caused; returns the event's own report. */
  private HandlingReport deliver(Object event) {
    HandlingReport report =
        event instanceof EventDelivery delivery ? events.receive(delivery) : events.receive(event);
    drain();
    return report;
  }

  synchronized EventResult operate(java.util.function.Consumer<SagaOperations> repair) {
    return record(
        "an operator action",
        () -> {
          repair.accept(runtime.operations());
          drain();
          return null;
        });
  }

  synchronized EventResult invoke(Runnable action) {
    return record(
        "an invoked action",
        () -> {
          action.run();
          drain();
          return null;
        });
  }

  private void drain() {
    transport.drain(events, runtime.commandReceiver());
  }

  synchronized EventResult elapse(Duration duration) {
    if (duration == null || duration.isNegative()) {
      throw new IllegalArgumentException("duration must be zero or positive, but is " + duration);
    }
    return reach(clock.instant().plus(duration));
  }

  synchronized EventResult reach(Instant instant) {
    if (instant == null || instant.isBefore(clock.instant())) {
      throw new IllegalArgumentException(
          "the time must not be before the clock's " + clock.instant() + ", but is " + instant);
    }
    clock.set(instant);
    return record(
        "time reaches " + instant,
        () -> {
          transport.deliverDue(events, runtime.commandReceiver(), clock::instant);
          if (recoverOnTime) {
            runtime.operations().recover();
            drain();
          }
          return null;
        });
  }

  /**
   * Runs {@code work} with a recording open and collects what it caused, labelled {@code cause} in
   * messages; the report {@code work} returns, if any, comes first.
   */
  private EventResult record(Object cause, Supplier<HandlingReport> work) {
    Map<String, InstanceView> before = new LinkedHashMap<>();
    storage.all().forEach(instance -> before.put(instance.sagaId(), view(instance)));
    int committedMark = interceptor.committedSnapshot().size();
    int attemptsMark = interceptor.attemptsSnapshot().size();
    int loggedMark = logger.logged().size();
    contexts.takeRejections();
    transport.takeOutcomes();
    transport.takeCommandFailures();

    Recording recording = new Recording();
    transport.record(recording);
    HandlingReport own;
    try {
      own = work.get();
    } finally {
      transport.record(null);
    }
    List<SagaOutcome> outcomeEvents = transport.takeOutcomes();
    List<CommandFailed> commandFailures = transport.takeCommandFailures();
    List<HandlingReport> reports = new ArrayList<>();
    if (own != null) {
      reports.add(own);
    }
    reports.addAll(recording.reports());

    Set<String> touchedIds = new LinkedHashSet<>();
    for (HandlingReport report : reports) {
      for (SagaHandlingResult result : report.results()) {
        if (result.sagaId() != null) {
          touchedIds.add(result.sagaId());
        }
      }
    }
    List<InstanceView> touched =
        touchedIds.stream()
            .map(storage::findById)
            .flatMap(Optional::stream)
            .map(this::view)
            .toList();
    List<RecordedCommand> committed = interceptor.committedSnapshot();
    List<RecordedCommand> attempts = interceptor.attemptsSnapshot();
    List<FixtureLogger.Logged> logged = logger.logged();
    EventResult result =
        new EventResult(
            cause,
            reports,
            committed.subList(Math.min(committedMark, committed.size()), committed.size()),
            attempts.subList(Math.min(attemptsMark, attempts.size()), attempts.size()),
            before,
            touched,
            recording.commandFailures(),
            logged.subList(Math.min(loggedMark, logged.size()), logged.size()),
            outcomeEvents,
            recording.setAside(),
            commandFailures);
    List<UnsupportedContextValueException> rejected = contexts.takeRejections();
    if (!rejected.isEmpty()) {
      throw Messages.unsupportedContextValue(this, result, rejected.get(0));
    }
    return result;
  }

  synchronized void seed(Object... seeded) {
    if (attached) {
      throw new IllegalStateException(
          NOT_IN_CONTEXT
              + "givenAggregates(...); save the aggregates through the application's repository");
    }
    if (!handlerMode) {
      throw new IllegalStateException(
          "givenAggregates(...) needs handler mode: build the fixture with"
              + " handlers(...) or handleAggregates()");
    }
    if (seeded == null) {
      throw new IllegalArgumentException("aggregates must not be null");
    }
    for (Object aggregate : seeded) {
      if (aggregate == null || !aggregateTypes.contains(aggregate.getClass())) {
        throw new IllegalArgumentException(
            (aggregate == null ? "null" : aggregate.getClass().getName())
                + " is not an @Aggregate registered with the fixture; register its class");
      }
      infrastructure.aggregateStore().orElseThrow().seed(aggregate);
    }
  }

  Optional<InstanceView> findInstance(Class<?> sagaType, String associationValue) {
    if (sagaType == null || associationValue == null) {
      throw new IllegalArgumentException("sagaType and associationValue must not be null");
    }
    List<SagaInstance> matching =
        storage.all().stream()
            .filter(instance -> instance.sagaType().equals(TypeNames.ofSaga(sagaType)))
            .filter(instance -> instance.associations().containsValue(associationValue))
            .toList();
    if (matching.size() > 1) {
      throw new SagaExpectationError(
          matching.size()
              + " "
              + sagaType.getSimpleName()
              + " instances are associated with '"
              + associationValue
              + "', so the lookup is ambiguous: "
              + matching.stream().map(SagaInstance::sagaId).toList()
              + "; use operations().findByAssociation(...) to see them all");
    }
    return matching.stream().findFirst().map(this::view);
  }

  Optional<InstanceView> current(String sagaId) {
    return storage.findById(sagaId).map(this::view);
  }

  /**
   * Compensation method name of {@code step} in {@code sagaType}, or the step name if none is
   * declared.
   */
  String compensationOf(String sagaType, String step) {
    return compensations.computeIfAbsent(sagaType, this::compensationsOf).getOrDefault(step, step);
  }

  /**
   * The compensation method names of the saga stored as {@code sagaType}, by the step they undo.
   * The stored type is the saga's {@code @Saga(name)} when it declares one, so the class is found
   * through the runtime's registered sagas, not by class name.
   */
  private Map<String, String> compensationsOf(String sagaType) {
    return runtime.sagaTypes().stream()
        .filter(type -> TypeNames.ofSaga(type).equals(sagaType))
        .findFirst()
        .map(Model::compensations)
        .orElse(Map.of());
  }

  private InstanceView view(SagaInstance instance) {
    return new InstanceView(
        instance, contexts.values(instance.sagaId()), storage.history(instance.sagaId()));
  }

  /**
   * Collects the model, handlers, failure rules and settings of one fixture ({@code
   * specs/009-saga-test-fixture} contracts/fixture-api.md). Setters reject {@code null} with {@link
   * IllegalArgumentException}. Not thread-safe.
   */
  public static final class Builder {

    private final Set<Class<?>> model = new LinkedHashSet<>();
    private final Map<Class<?>, Object> hosts = new LinkedHashMap<>();
    private final Map<Class<?>, Supplier<?>> sagaFactories = new LinkedHashMap<>();
    private final List<CommandFailureRule> rules = new ArrayList<>();
    private Instant start = FixtureClock.DEFAULT_START;
    private Duration maxTotalRetryBackoff;
    private boolean checkContextValues = true;
    private boolean handleAggregates;
    private OpenTelemetry openTelemetry = OpenTelemetry.noop();
    private SagaTelemetrySettings telemetry = SagaTelemetrySettings.defaults();
    private boolean outcomeEvents = true;
    private boolean commandFailedEvents = true;
    private final List<FailureClassifier> failureClassifierList = new ArrayList<>();
    private FailureClassifiers failureClassifiers;
    private int outboxCommandAttempts = 1;
    private RecoverySettings recovery = RecoverySettings.defaults();
    private DomainTypes domainTypes = DomainTypes.builtIn();
    private final List<AggregateEventSource> aggregateEventSources = new ArrayList<>();
    private final Map<String, String> properties = new LinkedHashMap<>();
    private MetadataAccessor metadataAccessor = MetadataAccessor.NONE;

    private Builder() {}

    /** Further model classes; repeatable, order kept, repeats ignored. */
    public Builder register(Class<?>... classes) {
      requireNonNull(classes, "classes");
      for (Class<?> type : classes) {
        model.add(requireNonNull(type, "model class"));
      }
      return this;
    }

    /**
     * Runs the {@code @CommandHandler}s, {@code @AggregateLoader}s and {@code @AggregateSaver}s of
     * these objects, and the handlers of the registered aggregates, as in production (handler mode,
     * FR-012). Each object's class is registered. Commands without a registered handler are still
     * only recorded.
     */
    public Builder handlers(Object... handlerHosts) {
      requireNonNull(handlerHosts, "handlerHosts");
      for (Object host : handlerHosts) {
        requireNonNull(host, "handler host");
        model.add(host.getClass());
        hosts.put(host.getClass(), host);
      }
      return this;
    }

    /**
     * Handler mode without a service host: the registered aggregates' handlers run on the in-memory
     * store.
     */
    public Builder handleAggregates() {
      this.handleAggregates = true;
      return this;
    }

    /**
     * Supplies objects of {@code sagaType}, for a saga that needs constructor arguments (FR-013);
     * asked once per unit of work. Other sagas are created with their no-argument constructor.
     */
    public <T> Builder sagaObjects(Class<T> sagaType, Supplier<? extends T> factory) {
      requireNonNull(sagaType, "sagaType");
      requireNonNull(factory, "factory");
      if (!sagaType.isAnnotationPresent(Saga.class)) {
        throw new IllegalArgumentException(sagaType.getName() + " is not a @Saga");
      }
      model.add(sagaType);
      sagaFactories.put(sagaType, factory);
      return this;
    }

    /** Every handling of a {@code commandType} command fails with {@code failure} (FR-008). */
    public <T> Builder failCommand(
        Class<T> commandType, Supplier<? extends RuntimeException> failure) {
      return failCommand(commandType, command -> true, failure, CommandFailureRule.ALWAYS);
    }

    /**
     * The next {@code times} handlings of a {@code commandType} command fail with {@code failure}.
     */
    public <T> Builder failCommand(
        Class<T> commandType, Supplier<? extends RuntimeException> failure, int times) {
      return failCommand(commandType, command -> true, failure, requirePositive(times));
    }

    /**
     * Every handling of a {@code commandType} command matching {@code matching} fails with {@code
     * failure}.
     */
    public <T> Builder failCommand(
        Class<T> commandType,
        Predicate<? super T> matching,
        Supplier<? extends RuntimeException> failure) {
      return failCommand(commandType, matching, failure, CommandFailureRule.ALWAYS);
    }

    /**
     * The next {@code times} handlings of a {@code commandType} command matching {@code matching}
     * fail with {@code failure}. Rules apply in the order given; the first match wins.
     */
    public <T> Builder failCommand(
        Class<T> commandType,
        Predicate<? super T> matching,
        Supplier<? extends RuntimeException> failure,
        int times) {
      requireNonNull(commandType, "commandType");
      requireNonNull(matching, "matching");
      requireNonNull(failure, "failure");
      if (times != CommandFailureRule.ALWAYS) {
        requirePositive(times);
      }
      rules.add(new CommandFailureRule(commandType, matching, failure, times));
      return this;
    }

    /** Where the {@link FixtureClock} starts; default {@link FixtureClock#DEFAULT_START}. */
    public Builder startingAt(Instant instant) {
      this.start = requireNonNull(instant, "instant");
      return this;
    }

    /** As {@code SagaRuntime.Builder.maxTotalRetryBackoff}; default the runtime's 30 seconds. */
    public Builder maxTotalRetryBackoff(Duration maximum) {
      requireNonNull(maximum, "maximum");
      if (maximum.isNegative() || maximum.isZero()) {
        throw new IllegalArgumentException(
            "maxTotalRetryBackoff must be positive, but is " + maximum);
      }
      this.maxTotalRetryBackoff = maximum;
      return this;
    }

    /**
     * Whether a {@code SagaContext} value durable storage cannot persist (a {@code BigDecimal},
     * say) fails the test (FR-019); default {@code true}.
     */
    public Builder checkContextValues(boolean check) {
      this.checkContextValues = check;
      return this;
    }

    /**
     * Records the runtime's spans and metrics through {@code openTelemetry}, for tests that assert
     * on them ({@code specs/010-otel-observability} FR-017); default {@link OpenTelemetry#noop()}.
     */
    public Builder openTelemetry(OpenTelemetry openTelemetry) {
      this.openTelemetry = requireNonNull(openTelemetry, "openTelemetry");
      return this;
    }

    /**
     * What is recorded through {@link #openTelemetry(OpenTelemetry)}; default {@link
     * SagaTelemetrySettings#defaults()}.
     */
    public Builder telemetry(SagaTelemetrySettings telemetry) {
      this.telemetry = requireNonNull(telemetry, "telemetry");
      return this;
    }

    /**
     * How the runtime recovers stalled compensations and abandoned starts ({@code
     * specs/015-saga-operations}). The fixture never schedules sweeps on a thread: with {@code
     * enabled}, {@code whenTimeElapses}, {@code whenTimeReaches} and {@code givenTimeElapses} run
     * one sweep after moving the clock; without it a test calls {@code operations().recover()}.
     * Default {@link RecoverySettings#defaults()}.
     */
    public Builder recovery(RecoverySettings recovery) {
      this.recovery = requireNonNull(recovery, "recovery");
      return this;
    }

    /**
     * Whether the runtime records outcome events ({@code specs/011-saga-outcome-events}); default
     * {@code true}, as in {@code SagaRuntime.Builder.outcomeEvents}.
     */
    public Builder outcomeEvents(boolean enabled) {
      this.outcomeEvents = enabled;
      return this;
    }

    /**
     * Whether a non-saga outbox command given up on is announced as a {@code CommandFailed} event
     * ({@code specs/022-outbox-failure-policy}); default {@code true}, as in {@code
     * SagaRuntime.Builder.commandFailedEvents}.
     */
    public Builder commandFailedEvents(boolean enabled) {
      this.commandFailedEvents = enabled;
      return this;
    }

    /**
     * Optional, repeatable: a classifier consulted, in registration order, before the failure
     * markers, for steps and outbox commands alike ({@code specs/022-outbox-failure-policy}), as
     * {@code SagaRuntime.Builder.failureClassifier}.
     *
     * @throws IllegalArgumentException if {@code classifier} is {@code null}, or {@link
     *     #failureClassifiers} was set
     */
    public Builder failureClassifier(FailureClassifier classifier) {
      requireNonNull(classifier, "classifier");
      if (failureClassifiers != null) {
        throw new IllegalArgumentException(
            "failureClassifiers(...) was set; add the classifier to that composition instead");
      }
      failureClassifierList.add(classifier);
      return this;
    }

    /**
     * Optional: the whole composition of classifiers, for example the application's own bean;
     * replaces {@link #failureClassifier} registrations.
     *
     * @throws IllegalArgumentException if {@code classifiers} is {@code null}, or {@link
     *     #failureClassifier} was called
     */
    public Builder failureClassifiers(FailureClassifiers classifiers) {
      requireNonNull(classifiers, "classifiers");
      if (!failureClassifierList.isEmpty()) {
        throw new IllegalArgumentException(
            "failureClassifier(...) was called; pass one composition or single classifiers");
      }
      this.failureClassifiers = classifiers;
      return this;
    }

    /**
     * How many times a failing outbox command is delivered before the fixture gives up on it and
     * reports it to the saga that sent it as {@code EXHAUSTED}; default 1. A failure marked {@code
     * FinalFailure} is given up on after one attempt whatever this is ({@code
     * specs/012-outbox-command-failure-feedback} contracts/fixture.md). A transport's own setting
     * is its {@code maxAttempts}.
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
     * Sets a property a {@code ${key[:default]}} deadline duration reads, as the application's
     * configuration would ({@code specs/017-saga-deadlines}); unset keys fall back to their
     * default.
     *
     * @throws IllegalArgumentException if {@code key} or {@code value} is {@code null}
     */
    public Builder property(String key, String value) {
      if (key == null || value == null) {
        throw new IllegalArgumentException("key and value must not be null");
      }
      properties.put(key, value);
      return this;
    }

    /**
     * Optional: the vocabularies of domain markers the model uses
     * (specs/016-marker-spi-jmolecules), for example {@code DomainTypes.of(new
     * JMoleculesDomainTypeResolver())}. Default {@link DomainTypes#builtIn()}, Saga Forge's
     * annotations only.
     *
     * @throws IllegalArgumentException if {@code domainTypes} is {@code null}
     */
    public Builder domainTypes(DomainTypes domainTypes) {
      requireNonNull(domainTypes, "domainTypes");
      this.domainTypes = domainTypes;
      return this;
    }

    /**
     * Optional, repeatable: a source of the events aggregates hold, as {@code
     * SagaRuntime.Builder.aggregateEventSource} (specs/016-marker-spi-jmolecules FR-026). It takes
     * effect where aggregate handlers run, that is in {@link #handlers} mode or with {@link
     * #handleAggregates}; the first registered source supporting an aggregate wins.
     *
     * @throws IllegalArgumentException if {@code source} is {@code null}
     */
    public Builder aggregateEventSource(AggregateEventSource source) {
      requireNonNull(source, "aggregateEventSource");
      aggregateEventSources.add(source);
      return this;
    }

    /**
     * Optional: the accessor that captures and restores process metadata, as {@code
     * SagaRuntime.Builder.metadataAccessor} ({@code specs/019-process-metadata}); the default
     * {@link MetadataAccessor#NONE} captures nothing. With an accessor, {@link #when(Object)}
     * starts a saga with what the accessor holds on the test thread, and saga code sees it
     * restored.
     *
     * @throws IllegalArgumentException if {@code metadataAccessor} is {@code null}
     */
    public Builder metadataAccessor(MetadataAccessor metadataAccessor) {
      requireNonNull(metadataAccessor, "metadataAccessor");
      this.metadataAccessor = metadataAccessor;
      return this;
    }

    /**
     * Builds the runtime over the fixture's plug-ins and starts it, validating the model as the
     * runtime's startup does (FR-003).
     *
     * @throws IllegalStateException if no class was registered
     * @throws SagaRuntimeStartupException if the model is invalid, with every error
     */
    public SagaFixture build() {
      if (model.isEmpty()) {
        throw new IllegalStateException(
            "No class was registered; use SagaFixture.of(YourSaga.class)");
      }
      Set<Class<?>> aggregateTypes = new LinkedHashSet<>();
      model.stream().filter(domainTypes::isAggregate).forEach(aggregateTypes::add);
      boolean handlerMode = !hosts.isEmpty() || handleAggregates;
      Set<Class<?>> handledTypes = new LinkedHashSet<>();
      hosts
          .keySet()
          .forEach(host -> handledTypes.addAll(Model.handledCommandTypes(host, domainTypes)));
      if (handlerMode) {
        aggregateTypes.forEach(
            aggregate -> handledTypes.addAll(Model.handledCommandTypes(aggregate, domainTypes)));
      }
      InMemorySagaInfrastructure infrastructure =
          InMemorySagaInfrastructure.builder()
              .startingAt(start)
              .checkContextValues(checkContextValues)
              .outboxCommandAttempts(outboxCommandAttempts)
              .metadataAccessor(metadataAccessor)
              .aggregates(aggregateTypes, domainTypes)
              .failureClassifiers(
                  failureClassifiers != null
                      ? failureClassifiers
                      : FailureClassifiers.of(failureClassifierList))
              .commandHandling(rules, handledTypes)
              .build();
      FixtureTransactions transactions =
          new FixtureTransactions(infrastructure::unitOfWorkSnapshot);
      FixtureObjects objects = new FixtureObjects(sagaFactories, hosts);

      SagaRuntime.Builder runtime =
          SagaRuntime.builder()
              .register(model.toArray(Class<?>[]::new))
              .domainTypes(domainTypes)
              .storage(infrastructure.storage())
              .contextStore(infrastructure.contextStore())
              .transactions(transactions)
              .dispatcher(infrastructure.dispatcher())
              .outbox(infrastructure.outbox())
              .handlerInstances(objects)
              .sagaObjects(objects)
              .aggregateResolver(infrastructure.aggregateStore().orElseThrow())
              .clock(infrastructure.clock());
      infrastructure.customize(runtime);
      runtime
          .openTelemetry(openTelemetry)
          .telemetry(telemetry)
          .outcomeEvents(outcomeEvents)
          .commandFailedEvents(commandFailedEvents)
          .recovery(recovery.withEnabled(false))
          .propertyResolver(key -> Optional.ofNullable(properties.get(key)))
          .metadataAccessor(metadataAccessor);
      if (maxTotalRetryBackoff != null) {
        runtime.maxTotalRetryBackoff(maxTotalRetryBackoff);
      }
      aggregateEventSources.forEach(runtime::aggregateEventSource);
      SagaRuntime started = runtime.build();
      started.start();
      return new SagaFixture(
          infrastructure,
          started,
          started,
          false,
          handlerMode,
          Set.copyOf(aggregateTypes),
          recovery.enabled());
    }

    private static int requirePositive(int times) {
      if (times < 1) {
        throw new IllegalArgumentException("times must be at least 1, but is " + times);
      }
      return times;
    }

    private static <T> T requireNonNull(T argument, String name) {
      if (argument == null) {
        throw new IllegalArgumentException(name + " must not be null");
      }
      return argument;
    }
  }
}
