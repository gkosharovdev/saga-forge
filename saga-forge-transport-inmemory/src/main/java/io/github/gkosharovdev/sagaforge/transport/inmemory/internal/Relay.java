package io.github.gkosharovdev.sagaforge.transport.inmemory.internal;

import io.github.gkosharovdev.sagaforge.core.failure.ClassificationSource;
import io.github.gkosharovdev.sagaforge.core.failure.ClassifiedFailure;
import io.github.gkosharovdev.sagaforge.core.failure.FailureCauses;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifiers;
import io.github.gkosharovdev.sagaforge.core.metadata.SagaMetadata;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailure;
import io.github.gkosharovdev.sagaforge.core.spi.CommandReceiver;
import io.github.gkosharovdev.sagaforge.core.spi.EventDelivery;
import io.github.gkosharovdev.sagaforge.core.spi.EventReceiver;
import io.github.gkosharovdev.sagaforge.core.spi.LocalTransaction;
import io.github.gkosharovdev.sagaforge.core.spi.MetadataAccessor;
import io.github.gkosharovdev.sagaforge.core.spi.OutboxCommand;
import io.github.gkosharovdev.sagaforge.core.spi.OutgoingMessages;
import io.github.gkosharovdev.sagaforge.core.spi.TransactionBoundary;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.core.spi.store.DeliveryFailure;
import io.github.gkosharovdev.sagaforge.core.spi.store.LeaderLease;
import io.github.gkosharovdev.sagaforge.core.spi.store.LeadershipLostException;
import io.github.gkosharovdev.sagaforge.core.spi.store.LeaseLostException;
import io.github.gkosharovdev.sagaforge.core.spi.store.LeasedMessages;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageKind;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStore;
import io.github.gkosharovdev.sagaforge.core.spi.store.NewMessage;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import io.github.gkosharovdev.sagaforge.core.spi.store.UnreadableMessageException;
import io.github.gkosharovdev.sagaforge.transport.inmemory.LeadershipStatus;
import io.github.gkosharovdev.sagaforge.transport.inmemory.TransportSettings;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The transport's runtime: appends outgoing messages to the {@link MessageStore} and delivers
 * committed ones in process ({@code specs/007-in-memory-transport} research §1, §5, §6, §9, §12).
 *
 * <p><strong>Not API.</strong> Public only because {@code InMemoryTransport} lives in another
 * package.
 *
 * <ul>
 *   <li>Several instances may share one store; only the relay holding the store's leadership leases
 *       messages ({@link LeaderElector}, {@code specs/013-active-standby-relay}). A relay that
 *       loses it leases nothing more but lets its deliveries in progress finish, renewing their
 *       message leases, so the next leader neither redelivers nor overtakes them.
 *   <li>A coordinator thread leases due messages when signalled or every poll interval, and hands
 *       each to a keyed worker lane; the store lets only the head of each ordering key be leased,
 *       so at most one message per key is in flight.
 *   <li>An event is delivered to {@link EventReceiver#receive(EventDelivery)} with its source
 *       instance when it has one (014) and its metadata (019), with the metadata restored on the
 *       delivering thread, and then marked consumed in a transaction of its own; a command goes to
 *       {@link CommandReceiver#receive(OutboxCommand)} and is marked consumed inside the handler's
 *       transaction.
 *   <li>A failure records the attempt and makes the message due again after a growing backoff; at
 *       {@code maxAttempts} it is set aside. An unreadable payload is set aside at once.
 *   <li>A failed command is classified by its markers ({@code FailureClassification.of}): a {@code
 *       FINAL} one is not retried. A saga-scoped command that failed for good ({@code FINAL}, or at
 *       {@code maxAttempts}, or unreadable) is reported to {@link CommandReceiver#receiveFailure}
 *       and set aside inside the reaction's transaction; if the report throws, the attempt counts
 *       as failed and the message is redelivered ({@code specs/012-outbox-command-failure-feedback}
 *       contracts/relay-classification.md). Like Spring Kafka's {@code DefaultErrorHandler}, the
 *       relay retries with its own back-off and hands what it gives up on to a recoverer: here, the
 *       saga runtime.
 *   <li>The same thread renews the leases of deliveries still running and, as leader, removes
 *       consumed messages older than the retention.
 * </ul>
 */
public final class Relay {

  private static final long NANOS_PER_MILLI = 1_000_000L;

  /** The set-aside reason of a command whose handler failed with a {@code FinalFailure} (012). */
  static final String FINAL_FAILURE = "FINAL_FAILURE";

  static final String MAX_ATTEMPTS = "MAX_ATTEMPTS";

  private final MetadataAccessor metadataAccessor;
  private final LogAppender appender;
  private final CommandRetryBudgets budgets;
  private final MessageStore messageStore;
  private final TransactionBoundary transactions;
  private final TransportSettings settings;
  private final FailureClassifiers failureClassifiers;
  private final Clock clock;
  private final Logger logger;
  private final Executor hostExecutor;
  private final TransportInstrumentation instrumentation;
  private final String consumerId = UUID.randomUUID().toString();
  private final LeaderElector elector;
  private final Map<String, StoredMessage> inFlight = new ConcurrentHashMap<>();
  private final List<Consumer<StoredMessage>> deliveredListeners = new CopyOnWriteArrayList<>();
  private final ReentrantLock lock = new ReentrantLock();
  private final Condition wakeUp = lock.newCondition();

  private boolean signalled;
  private volatile State state = State.CREATED;
  private EventReceiver events;
  private CommandReceiver commands;
  private KeyedWorkers workers;
  private Thread coordinator;
  private Instant nextSweep;
  private Instant nextRenewal;

  private enum State {
    CREATED,
    RUNNING,
    STOPPING,
    STOPPED
  }

  public Relay(
      MessageStore messageStore,
      TransactionBoundary transactions,
      TransportSettings settings,
      Clock clock,
      Logger logger,
      Executor hostExecutor,
      TransportInstrumentation instrumentation) {
    this(
        messageStore,
        transactions,
        settings,
        clock,
        logger,
        hostExecutor,
        instrumentation,
        LeaderElector.backgroundScheduling(),
        DomainTypes.builtIn(),
        MetadataAccessor.NONE);
  }

  /**
   * @param leaderScheduling the thread leadership rounds run on (013)
   * @param domainTypes the vocabularies ordering keys read identifiers with (016)
   */
  public Relay(
      MessageStore messageStore,
      TransactionBoundary transactions,
      TransportSettings settings,
      Clock clock,
      Logger logger,
      Executor hostExecutor,
      TransportInstrumentation instrumentation,
      Supplier<ScheduledExecutorService> leaderScheduling,
      DomainTypes domainTypes) {
    this(
        messageStore,
        transactions,
        settings,
        clock,
        logger,
        hostExecutor,
        instrumentation,
        leaderScheduling,
        domainTypes,
        MetadataAccessor.NONE);
  }

  /**
   * @param metadataAccessor captures the metadata of published events and restores each delivered
   *     message's around its delivery ({@code specs/019-process-metadata}); pass the runtime's
   */
  public Relay(
      MessageStore messageStore,
      TransactionBoundary transactions,
      TransportSettings settings,
      Clock clock,
      Logger logger,
      Executor hostExecutor,
      TransportInstrumentation instrumentation,
      Supplier<ScheduledExecutorService> leaderScheduling,
      DomainTypes domainTypes,
      MetadataAccessor metadataAccessor) {
    this(
        messageStore,
        transactions,
        settings,
        clock,
        logger,
        hostExecutor,
        instrumentation,
        leaderScheduling,
        domainTypes,
        metadataAccessor,
        FailureClassifiers.none());
  }

  /**
   * @param failureClassifiers classify a failed command before the markers (022)
   */
  public Relay(
      MessageStore messageStore,
      TransactionBoundary transactions,
      TransportSettings settings,
      Clock clock,
      Logger logger,
      Executor hostExecutor,
      TransportInstrumentation instrumentation,
      Supplier<ScheduledExecutorService> leaderScheduling,
      DomainTypes domainTypes,
      MetadataAccessor metadataAccessor,
      FailureClassifiers failureClassifiers) {
    this.failureClassifiers = failureClassifiers;
    this.metadataAccessor = metadataAccessor;
    this.appender = new LogAppender(domainTypes, logger, instrumentation);
    this.budgets = new CommandRetryBudgets(settings, domainTypes);
    this.messageStore = messageStore;
    this.transactions = transactions;
    this.settings = settings;
    this.clock = clock;
    this.logger = logger;
    this.hostExecutor = hostExecutor;
    this.instrumentation = instrumentation;
    this.elector =
        new LeaderElector(
            messageStore.leaderElection(),
            settings.leadership(),
            clock,
            consumerId,
            hostName(),
            logger,
            instrumentation,
            leaderScheduling);
  }

  // ----- appending
  // -----------------------------------------------------------------------------------------

  /** Appends the batch in the active transaction ({@code Outbox.store}, IN_TRANSACTION). */
  public void store(OutgoingMessages batch) {
    LocalTransaction tx =
        transactions
            .current()
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "the in-memory transport's outbox needs the unit of work's transaction to be active"));
    appender.append(
        messageStore,
        tx,
        appender.entries(batch, clock.instant(), instrumentation.currentContext()));
  }

  /** Whether the message store keeps due times and cancels ({@code specs/017-saga-deadlines}). */
  public boolean supportsScheduling() {
    return messageStore.supportsScheduling();
  }

  /**
   * Cancels scheduled messages in the unit of work's transaction ({@code Outbox.cancel}, 017).
   *
   * @param messageIds the scheduled messages to cancel
   * @return the ids that were waiting and are now cancelled
   */
  public java.util.Set<String> cancel(java.util.Collection<String> messageIds) {
    LocalTransaction tx =
        transactions
            .current()
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "the in-memory transport's outbox cancels only inside the unit of work's transaction"));
    return messageStore.cancel(tx, messageIds, clock.instant());
  }

  /**
   * Moves a scheduled message's due time in the unit of work's transaction ({@code
   * Outbox.reschedule}, {@code specs/021-sender-command-identity}).
   *
   * @return whether the message was pending and is now due at {@code notBefore}
   */
  public boolean reschedule(String messageId, Instant notBefore) {
    LocalTransaction tx =
        transactions
            .current()
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "the in-memory transport's outbox reschedules only inside the unit of work's transaction"));
    return messageStore.reschedule(tx, messageId, notBefore, clock.instant());
  }

  /**
   * Appends an event published outside any unit of work: in the host's active transaction if there
   * is one, otherwise in a transaction of its own, then signals.
   */
  public void publish(Object event) {
    if (event == null) {
      throw new IllegalArgumentException("domainEvent must not be null");
    }
    NewMessage entry =
        appender.published(
            event, clock.instant(), instrumentation.currentContext(), captureMetadata());
    var active = transactions.current();
    if (active.isPresent()) {
      messageStore.append(active.get(), List.of(entry));
      return;
    }
    LocalTransaction tx = transactions.begin();
    try {
      messageStore.append(tx, List.of(entry));
      tx.commit();
    } catch (RuntimeException | Error failure) {
      rollBackQuietly(tx, failure);
      throw failure;
    }
    signal();
  }

  /** Wakes the coordinator; never blocks for long. */
  public void signal() {
    lock.lock();
    try {
      signalled = true;
      wakeUp.signalAll();
    } finally {
      lock.unlock();
    }
  }

  // ----- lifecycle
  // -----------------------------------------------------------------------------------------

  /**
   * Starts delivering, first or again after {@link #stop(Duration)}; a restart leases afresh what
   * the stop released.
   *
   * @throws IllegalStateException if running, still stopping, or the previous coordinator has not
   *     ended yet
   */
  public synchronized void start(EventReceiver eventReceiver, CommandReceiver commandReceiver) {
    if (state != State.CREATED && state != State.STOPPED) {
      throw new IllegalStateException("the transport is " + state + "; stop it before a start");
    }
    if (coordinator != null && coordinator.isAlive()) {
      throw new IllegalStateException(
          "the transport's previous relay thread has not ended yet; stop it with a longer timeout");
    }
    if (eventReceiver == null) {
      throw new IllegalArgumentException("eventReceiver must not be null");
    }
    this.events = eventReceiver;
    this.commands = commandReceiver;
    this.workers = new KeyedWorkers(settings.workers(), hostExecutor);
    Instant now = clock.instant();
    elector.start();
    this.nextSweep = now;
    this.nextRenewal = now.plus(settings.leaseDuration().dividedBy(2));
    state = State.RUNNING;
    coordinator = new Thread(this::coordinate, "saga-forge-transport-relay");
    coordinator.setDaemon(true);
    coordinator.start();
    logger.log(
        Level.INFO,
        () -> "saga.transport.started consumer=" + consumerId + " workers=" + settings.workers());
  }

  /**
   * Stops leasing, waits up to {@code timeout} for running deliveries, then releases the remaining
   * leases.
   */
  public void stop(Duration timeout) {
    Thread running;
    synchronized (this) {
      if (state != State.RUNNING) {
        state = State.STOPPED;
        return;
      }
      state = State.STOPPING;
      running = coordinator;
    }
    signal();
    long deadline = System.nanoTime() + timeout.toNanos();
    try {
      running.join(Math.max(1, timeout.toMillis()));
      while (!inFlight.isEmpty() && System.nanoTime() < deadline) {
        Thread.sleep(10);
      }
      workers.shutdown(Math.max(1, (deadline - System.nanoTime()) / NANOS_PER_MILLI));
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
    try {
      messageStore.release(consumerId);
    } catch (RuntimeException failure) {
      logger.log(Level.WARNING, "saga.transport.releaseFailed consumer=" + consumerId, failure);
    }
    elector.resign();
    synchronized (this) {
      state = State.STOPPED;
    }
    logger.log(
        Level.INFO,
        () -> "saga.transport.stopped consumer=" + consumerId + " unfinished=" + inFlight.size());
  }

  public boolean isRunning() {
    return state == State.RUNNING;
  }

  public String consumerId() {
    return consumerId;
  }

  /**
   * @return this relay's leadership role and the store's leader as last seen (013)
   */
  public LeadershipStatus leadership() {
    return elector.status();
  }

  public void onDelivered(Consumer<StoredMessage> listener) {
    if (listener == null) {
      throw new IllegalArgumentException("listener must not be null");
    }
    deliveredListeners.add(listener);
  }

  /** Removes consumed messages older than the retention now; returns how many (FR-019). */
  public int sweepRetention() {
    Instant cutoff = clock.instant().minus(settings.retention());
    int total = 0;
    int deleted;
    do {
      deleted = messageStore.purgeConsumed(cutoff, 1_000);
      total += deleted;
    } while (deleted == 1_000);
    return total;
  }

  // ----- coordinator
  // ---------------------------------------------------------------------------------------

  private void coordinate() {
    while (state == State.RUNNING) {
      try {
        housekeeping();
        int leased = pollOnce();
        if (leased == 0 || inFlight.size() >= settings.leaseBatchSize()) {
          awaitSignal();
        }
      } catch (RuntimeException failure) {
        logger.log(Level.WARNING, "saga.transport.pollFailed consumer=" + consumerId, failure);
        awaitSignal();
      }
    }
  }

  private int pollOnce() {
    int room = settings.leaseBatchSize() - inFlight.size();
    if (room <= 0) {
      return 0;
    }
    Optional<LeaderLease> leadership = elector.leadership();
    if (leadership.isEmpty()) {
      return 0;
    }
    LeasedMessages leased;
    try {
      leased =
          messageStore.lease(leadership.get(), clock.instant(), settings.leaseDuration(), room);
    } catch (LeadershipLostException lost) {
      elector.stepDown(lost.staleLease());
      return 0;
    }
    for (UnreadableMessageException unreadable : leased.unreadable()) {
      String reason = "UNREADABLE: " + unreadable.getMessage();
      StoredMessage message = unreadable.leased();
      if (reportable(message)) {
        report(
            message,
            unreadable,
            FailureClassification.FINAL,
            ClassificationSource.NONE,
            FailureCauses.of(unreadable, null),
            reason,
            null);
      } else {
        setAside(message, unreadable, reason);
      }
    }
    for (StoredMessage message : leased.readable()) {
      inFlight.put(message.messageId(), message);
      workers.submit(message.orderingKey(), () -> deliver(message));
    }
    return leased.size();
  }

  private void awaitSignal() {
    lock.lock();
    try {
      if (!signalled && state == State.RUNNING) {
        wakeUp.await(settings.pollInterval().toMillis(), TimeUnit.MILLISECONDS);
      }
      signalled = false;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      state = State.STOPPING;
    } finally {
      lock.unlock();
    }
  }

  private void housekeeping() {
    Instant now = clock.instant();
    if (!now.isBefore(nextRenewal)) {
      renewLeases(now);
      nextRenewal = now.plus(settings.leaseDuration().dividedBy(2));
    }
    if (!now.isBefore(nextSweep) && elector.isLeading()) {
      try {
        sweepRetention();
      } catch (RuntimeException failure) {
        logger.log(Level.WARNING, "saga.transport.retentionFailed", failure);
      }
      nextSweep = now.plus(settings.retentionSweepInterval());
    }
  }

  private void renewLeases(Instant now) {
    if (inFlight.isEmpty()) {
      return;
    }
    Set<String> lost =
        messageStore.renew(
            consumerId, Set.copyOf(inFlight.keySet()), now.plus(settings.leaseDuration()));
    lost.forEach(id -> logger.log(Level.WARNING, () -> "saga.transport.leaseLost message=" + id));
  }

  // ----- delivery
  // ------------------------------------------------------------------------------------------

  /**
   * The publishing thread's metadata, sanitised; empty if the accessor throws (019 FR-019). Logs
   * keys only, never values.
   */
  private SagaMetadata captureMetadata() {
    Map<String, String> captured;
    try {
      captured = metadataAccessor.capture();
    } catch (RuntimeException failure) {
      logger.log(Level.WARNING, "saga.metadata.capture.failed", failure);
      return SagaMetadata.empty();
    }
    return SagaMetadata.sanitized(
        captured, key -> logger.log(Level.WARNING, () -> "saga.metadata.entry.dropped key=" + key));
  }

  /** Restores {@code metadata} on this thread; a failing restore or close is logged only. */
  private MetadataAccessor.Scope restoreMetadata(SagaMetadata metadata) {
    MetadataAccessor.Scope opened;
    try {
      opened = metadataAccessor.restore(metadata);
    } catch (RuntimeException failure) {
      logger.log(Level.WARNING, "saga.metadata.restore.failed", failure);
      return MetadataAccessor.Scope.NOOP;
    }
    if (opened == null) {
      return MetadataAccessor.Scope.NOOP;
    }
    return () -> {
      try {
        opened.close();
      } catch (RuntimeException failure) {
        logger.log(Level.WARNING, "saga.metadata.restore.failed", failure);
      }
    };
  }

  /** Delivers {@code message} with its metadata restored on this thread (019). */
  private void deliver(StoredMessage message) {
    try (MetadataAccessor.Scope restored = restoreMetadata(message.metadata())) {
      deliverRestored(message);
    }
  }

  private void deliverRestored(StoredMessage message) {
    TransportInstrumentation.Delivery span = instrumentation.startDelivery(message);
    try {
      if (message.kind() == MessageKind.EVENT) {
        // 014: an event recorded in a unit of work names its source instance, which the runtime
        // leaves out when it ran the event in process (Property 47).
        // 019: the stored metadata, not a capture on the relay thread, is the delivery's.
        events.receive(
            new EventDelivery(message.payload(), message.sourceSagaId(), message.metadata()));
        messageStore.markConsumed(consumerId, message.messageId(), clock.instant());
        notifyDelivered(message);
      } else {
        if (commands == null) {
          throw new IllegalStateException(
              "no CommandReceiver was given to the transport, but message "
                  + message.messageId()
                  + " is a outbox command");
        }
        commands.receive(
            new OutboxCommand(
                message.commandId(),
                message.payload(),
                tx ->
                    messageStore.markConsumed(tx, consumerId, message.messageId(), clock.instant()),
                message.metadata()));
      }
      logger.log(Level.DEBUG, () -> "saga.transport.delivered message=" + message.messageId());
    } catch (LeaseLostException lost) {
      logger.log(Level.WARNING, () -> "saga.transport.leaseLost message=" + message.messageId());
    } catch (RuntimeException | Error failure) {
      span.fail(failure);
      if (message.kind() == MessageKind.COMMAND) {
        commandFailed(message, failure, span);
      } else {
        failed(message, failure);
      }
    } finally {
      span.close();
      inFlight.remove(message.messageId());
      signal();
    }
  }

  private void failed(StoredMessage message, Throwable failure) {
    if (message.attempts() >= settings.maxAttempts()) {
      setAside(message, failure, MAX_ATTEMPTS);
      return;
    }
    retryLater(message, failure);
  }

  /**
   * A failed command (contracts/relay-classification.md): a {@code FINAL} failure, or any failure
   * at its budget's {@code maxAttempts}, is given up on, reported to the receiver and set aside;
   * any other failure is retried after the back-off.
   */
  private void commandFailed(
      StoredMessage message, Throwable failure, TransportInstrumentation.Delivery span) {
    CommandRetryBudgets.Budget budget =
        budgets.budgetFor(
            message.payloadType(), message.payload() == null ? null : message.payload().getClass());
    ClassifiedFailure classified = failureClassifiers.classify(failure, budget.retryOn());
    span.classified(classified);
    boolean isFinal = classified.classification() == FailureClassification.FINAL;
    if (!isFinal && message.attempts() < budget.maxAttempts()) {
      retryLater(message, failure, budget.waitAfter(message.attempts()));
      return;
    }
    String reason = isFinal ? FINAL_FAILURE : MAX_ATTEMPTS;
    if (reportable(message)) {
      report(
          message,
          failure,
          isFinal ? FailureClassification.FINAL : FailureClassification.EXHAUSTED,
          classified.source(),
          classified.causes(),
          reason,
          span);
    } else {
      setAside(message, failure, reason, classifiedKeys(classified.source(), classified.causes()));
    }
  }

  /**
   * A command with a receiver to report it to: since 022 every command, saga-scoped or not (F1).
   */
  private boolean reportable(StoredMessage message) {
    return message.kind() == MessageKind.COMMAND && commands != null && message.commandId() != null;
  }

  /**
   * Reports a command that failed for good and sets it aside inside the reaction's transaction
   * (C3). If the report throws, the attempt counts as failed and the message is redelivered (C4).
   *
   * @param span the delivery span, {@code null} for an unreadable message, which has none
   */
  private void report(
      StoredMessage message,
      Throwable failure,
      FailureClassification classification,
      ClassificationSource source,
      FailureCauses causes,
      String reason,
      TransportInstrumentation.Delivery span) {
    DeliveryFailure recorded = DeliveryFailure.of(failure, clock.instant());
    CommandFailure report =
        new CommandFailure(
            message.commandId(),
            classification,
            failure.getClass().getName(),
            message.attempts(),
            causes);
    try {
      commands.receiveFailure(
          report,
          (tx, reaction) ->
              messageStore.setAside(
                  tx, consumerId, message.messageId(), recorded, reason, reaction));
    } catch (LeaseLostException lost) {
      logger.log(Level.WARNING, () -> "saga.transport.leaseLost message=" + message.messageId());
      return;
    } catch (UnsupportedOperationException unsupported) {
      if (message.commandId().sagaScoped()) {
        logReportFailed(message, unsupported);
        retryLater(message, failure);
        return;
      }
      // A receiver written before 022 does not take non-saga reports: set aside as before.
      setAside(message, failure, reason, classifiedKeys(source, causes));
      return;
    } catch (RuntimeException | Error reportFailure) {
      logReportFailed(message, reportFailure);
      retryLater(message, failure);
      return;
    }
    if (span != null) {
      span.reported(classification, source);
    } else {
      instrumentation.commandReported(classification, source);
    }
    logger.log(
        Level.WARNING,
        () ->
            "saga.transport.setAside message="
                + message.messageId()
                + " type="
                + message.payloadType()
                + " attempts="
                + message.attempts()
                + " reason="
                + reason
                + " reported="
                + classification
                + classifiedKeys(source, causes),
        failure);
  }

  private void logReportFailed(StoredMessage message, Throwable reportFailure) {
    logger.log(
        Level.WARNING,
        "saga.transport.reportFailed message="
            + message.messageId()
            + " type="
            + message.payloadType()
            + " attempts="
            + message.attempts(),
        reportFailure);
  }

  /** Records the failed attempt and makes the message due again after the back-off. */
  private void retryLater(StoredMessage message, Throwable failure) {
    retryLater(
        message,
        failure,
        Backoff.after(message.attempts(), settings.initialBackoff(), settings.maxBackoff()));
  }

  /** Records the failed attempt and makes the message due again after {@code wait}. */
  private void retryLater(StoredMessage message, Throwable failure, Duration wait) {
    Instant now = clock.instant();
    DeliveryFailure recorded = DeliveryFailure.of(failure, now);
    try {
      messageStore.recordFailure(consumerId, message.messageId(), recorded, now.plus(wait));
      logger.log(
          Level.DEBUG,
          () ->
              "saga.transport.deliveryFailed message="
                  + message.messageId()
                  + " attempts="
                  + message.attempts()
                  + " retryIn="
                  + wait);
    } catch (RuntimeException writeFailure) {
      logger.log(
          Level.WARNING,
          "saga.transport.failureNotRecorded message=" + message.messageId(),
          writeFailure);
    }
  }

  private void setAside(StoredMessage message, Throwable failure, String reason) {
    setAside(message, failure, reason, "");
  }

  /** {@code " source=<source> decidedBy=<type>"}, the decider left out when none decided. */
  private static String classifiedKeys(ClassificationSource source, FailureCauses causes) {
    return " source="
        + source
        + (causes.decidingType() != null ? " decidedBy=" + causes.decidingType() : "");
  }

  private void setAside(StoredMessage message, Throwable failure, String reason, String keys) {
    try {
      messageStore.setAside(
          consumerId, message.messageId(), DeliveryFailure.of(failure, clock.instant()), reason);
      logger.log(
          Level.WARNING,
          () ->
              "saga.transport.setAside message="
                  + message.messageId()
                  + " type="
                  + message.payloadType()
                  + " attempts="
                  + message.attempts()
                  + " reason="
                  + reason
                  + keys,
          failure);
    } catch (RuntimeException writeFailure) {
      logger.log(
          Level.WARNING,
          "saga.transport.setAsideFailed message=" + message.messageId(),
          writeFailure);
    }
  }

  private void notifyDelivered(StoredMessage message) {
    for (Consumer<StoredMessage> listener : deliveredListeners) {
      try {
        listener.accept(message);
      } catch (RuntimeException failure) {
        logger.log(
            Level.WARNING, "saga.transport.listenerFailed message=" + message.messageId(), failure);
      }
    }
  }

  private void rollBackQuietly(LocalTransaction tx, Throwable cause) {
    try {
      tx.rollback();
    } catch (RuntimeException rollbackFailure) {
      cause.addSuppressed(rollbackFailure);
    }
  }

  private static String hostName() {
    return HostName.VALUE;
  }

  /** Looked up once per JVM: {@code InetAddress.getLocalHost()} can be slow. */
  private static final class HostName {

    static final String VALUE = lookUp();

    private static String lookUp() {
      String fromEnvironment = System.getenv("HOSTNAME");
      if (fromEnvironment != null && !fromEnvironment.isBlank()) {
        return fromEnvironment;
      }
      try {
        return InetAddress.getLocalHost().getHostName();
      } catch (Exception unknown) {
        return "unknown";
      }
    }
  }
}
