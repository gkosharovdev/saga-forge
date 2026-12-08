package io.github.gkosharovdev.sagaforge.test;

import io.github.gkosharovdev.sagaforge.core.annotation.RetryPolicy;
import io.github.gkosharovdev.sagaforge.core.command.CommandFailed;
import io.github.gkosharovdev.sagaforge.core.command.CommandId;
import io.github.gkosharovdev.sagaforge.core.failure.ClassifiedFailure;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassifiers;
import io.github.gkosharovdev.sagaforge.core.metadata.SagaMetadata;
import io.github.gkosharovdev.sagaforge.core.outcome.SagaOutcome;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailure;
import io.github.gkosharovdev.sagaforge.core.spi.CommandFailureReaction;
import io.github.gkosharovdev.sagaforge.core.spi.CommandReceiver;
import io.github.gkosharovdev.sagaforge.core.spi.EventDelivery;
import io.github.gkosharovdev.sagaforge.core.spi.EventDispatcher;
import io.github.gkosharovdev.sagaforge.core.spi.EventReceiver;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingReport;
import io.github.gkosharovdev.sagaforge.core.spi.MetadataAccessor;
import io.github.gkosharovdev.sagaforge.core.spi.Outbox;
import io.github.gkosharovdev.sagaforge.core.spi.OutboxCommand;
import io.github.gkosharovdev.sagaforge.core.spi.OutgoingCommand;
import io.github.gkosharovdev.sagaforge.core.spi.OutgoingMessages;
import io.github.gkosharovdev.sagaforge.core.spi.ScheduledMessage;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.core.spi.store.DeliveryFailure;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageKind;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The in-memory transport (research §4): an {@code IN_TRANSACTION} outbox that releases a batch
 * only once its unit of work committed, and a dispatcher; what they hand off waits in one queue
 * that {@link #drain} delivers on the calling thread, in order, events to an {@code EventReceiver}
 * and outbox commands to a {@code CommandReceiver}, until nothing is left. Delivery is synchronous;
 * no lease or ordering across aggregates is simulated. A drain started on a thread that is already
 * draining returns at once: the outer drain delivers what was queued.
 *
 * <p>A failing outbox command is classified as the in-memory transport's relay classifies it
 * ({@code specs/012-outbox-command-failure-feedback} contracts/fixture.md, {@code
 * specs/022-outbox-failure-policy}): through the {@link FailureClassifiers} the runtime uses, with
 * the command's declared {@code retryOn}. A {@code FINAL} failure is given up on after one attempt;
 * any other is delivered again, up to the command's declared {@code @Command(retry)} attempts,
 * advancing the clock by its backoff, or else up to {@code outboxCommandAttempts} attempts, at
 * once. Every command given up on is reported to {@code CommandReceiver.receiveFailure} as {@code
 * FINAL} or {@code EXHAUSTED}: a saga's reacts in the same drain, any other is announced as a
 * {@link CommandFailed} event, which is collected, not delivered. Every failed attempt and every
 * give-up, saga-scoped or not, goes to the open {@link Recording}.
 *
 * <p>Outcome events ({@code specs/011-saga-outcome-events}) of committed batches are collected for
 * {@link EventResult#outcomeEvents()} instead of being queued: the runtime hands them to no saga.
 *
 * <p>A keyed outbox command or keyed scheduled command whose id the fixture stored before, since it
 * was created or reset, is not stored again ({@code specs/021-sender-command-identity}): the repeat
 * is logged as {@code saga.command.duplicate}, as the in-memory transport logs it. A cancelled one
 * frees its id, so the same key schedules again (booking-service SF-26).
 */
final class LoopBackTransport implements EventDispatcher, Outbox {

  /** Default of the most deliveries one drain makes before it assumes sagas feed each other. */
  static final int MAX_DELIVERIES = 10_000;

  private final int outboxCommandAttempts;
  private final int maxDeliveries;
  private final Deque<Object> queue = new ArrayDeque<>();

  /** Each stored batch, by identity, with what is left of it once keyed repeats are dropped. */
  private final Map<OutgoingMessages, OutgoingMessages> staged = new IdentityHashMap<>();

  private final List<SagaOutcome> outcomes = new ArrayList<>();
  private final List<CommandFailed> commandFailures = new ArrayList<>();
  private final FailureClassifiers classifiers;
  private final DomainTypes domainTypes;
  private final Consumer<Duration> retryPause;
  private final ScheduledMessages scheduled;
  private final KeyedMessageIds keyedIds;
  private final System.Logger logger;
  private final MetadataAccessor metadataAccessor;
  private final FixtureCommandInterceptor interceptor;
  private final SetAsideCommands setAside;
  private final Supplier<Instant> now;
  private final ThreadLocal<Boolean> draining = ThreadLocal.withInitial(() -> false);
  private volatile Recording recording;

  /**
   * @param outboxCommandAttempts attempts of a failing outbox command before it is given up on; at
   *     least 1
   * @param maxDeliveries most deliveries of one drain; at least 1
   * @param scheduled where deadlines and scheduled commands wait until due (017)
   * @param keyedIds the keyed message ids stored so far (021)
   * @param logger where a keyed repeat is reported (021)
   * @param metadataAccessor captures the metadata of an event published outside any unit of work
   *     (019)
   * @param interceptor told when an outbox command is being delivered
   * @param classifiers classify a failed command, as the runtime's (022)
   * @param domainTypes find a command type's declared retry budget (022)
   * @param retryPause waits out a declared budget's backoff, by advancing the fixture clock (022)
   * @param setAside keeps the commands given up on, for an operator (023)
   * @param now the fixture clock's time
   */
  LoopBackTransport(
      int outboxCommandAttempts,
      int maxDeliveries,
      ScheduledMessages scheduled,
      KeyedMessageIds keyedIds,
      System.Logger logger,
      MetadataAccessor metadataAccessor,
      FixtureCommandInterceptor interceptor,
      FailureClassifiers classifiers,
      DomainTypes domainTypes,
      Consumer<Duration> retryPause,
      SetAsideCommands setAside,
      Supplier<Instant> now) {
    this.setAside = setAside;
    this.now = now;
    this.classifiers = classifiers;
    this.domainTypes = domainTypes;
    this.retryPause = retryPause;
    this.outboxCommandAttempts = outboxCommandAttempts;
    this.maxDeliveries = maxDeliveries;
    this.scheduled = scheduled;
    this.keyedIds = keyedIds;
    this.logger = logger;
    this.metadataAccessor = metadataAccessor;
    this.interceptor = interceptor;
  }

  @Override
  public synchronized void dispatch(Object domainEvent) {
    if (domainEvent == null) {
      throw new IllegalArgumentException("domainEvent must not be null");
    }
    queue.add(new EventDelivery(domainEvent, null, captured()));
  }

  /** What the accessor holds on this thread; a failing accessor gives empty metadata. */
  private SagaMetadata captured() {
    try {
      return SagaMetadata.sanitized(metadataAccessor.capture(), key -> {});
    } catch (RuntimeException failure) {
      return SagaMetadata.empty();
    }
  }

  @Override
  public void registerSagaType(Class<?> sagaClass) {
    if (sagaClass == null) {
      throw new IllegalArgumentException("sagaClass must not be null");
    }
  }

  @Override
  public Timing timing() {
    return Timing.IN_TRANSACTION;
  }

  @Override
  public boolean supportsCommands() {
    return true;
  }

  @Override
  public boolean supportsScheduling() {
    return true;
  }

  @Override
  public synchronized void store(OutgoingMessages batch) {
    OutgoingMessages kept = withoutKeyedRepeats(batch);
    if (kept != null) {
      staged.put(batch, kept);
      scheduled.add(kept.scheduled(), kept.metadata());
    }
  }

  /**
   * @return {@code batch} without the keyed commands whose ids were stored before (021), or {@code
   *     null} if nothing is left of it
   */
  private OutgoingMessages withoutKeyedRepeats(OutgoingMessages batch) {
    List<OutgoingCommand> commands =
        batch.commands().stream()
            .filter(command -> isNew(command.commandId(), command.commandId().value(), batch))
            .toList();
    List<ScheduledMessage> scheduledMessages =
        batch.scheduled().stream()
            .filter(message -> isNew(message.commandId(), message.messageId(), batch))
            .toList();
    if (commands.size() == batch.commands().size()
        && scheduledMessages.size() == batch.scheduled().size()) {
      return batch;
    }
    if (commands.isEmpty()
        && scheduledMessages.isEmpty()
        && batch.events().isEmpty()
        && batch.recordedEvents().isEmpty()) {
      return null;
    }
    return new OutgoingMessages(
        batch.unitOfWorkId(),
        batch.sagaType(),
        batch.sagaId(),
        batch.events(),
        commands,
        batch.recordedEvents(),
        scheduledMessages,
        batch.metadata());
  }

  private boolean isNew(CommandId commandId, String messageId, OutgoingMessages batch) {
    if (commandId == null || !commandId.keyed() || keyedIds.claim(messageId)) {
      return true;
    }
    logger.log(
        System.Logger.Level.INFO,
        "saga.command.duplicate commandType="
            + commandId.commandType()
            + " commandId="
            + messageId
            + (batch.sagaId() == null ? "" : " sagaId=" + batch.sagaId()));
    return false;
  }

  @Override
  public Set<String> cancel(Collection<String> messageIds) {
    Set<String> cancelled = scheduled.cancel(messageIds);
    keyedIds.release(cancelled);
    return cancelled;
  }

  @Override
  public boolean reschedule(String messageId, Instant notBefore) {
    return scheduled.reschedule(messageId, notBefore);
  }

  @Override
  public synchronized void committed(OutgoingMessages batch) {
    OutgoingMessages kept = staged.remove(batch);
    if (kept != null) {
      for (Object event : kept.events()) {
        if (event instanceof SagaOutcome outcome) {
          outcomes.add(outcome);
        } else if (event instanceof CommandFailed failed) {
          commandFailures.add(failed);
        } else {
          // 014: delivered with the instance that recorded it, as the in-memory transport does.
          queue.add(new EventDelivery(event, kept.sagaId(), kept.metadata()));
        }
      }
      kept.commands().forEach(command -> queue.add(new QueuedCommand(command, kept.metadata())));
    }
  }

  /**
   * @return the outcome events committed since the last call, in commit order
   */
  synchronized List<SagaOutcome> takeOutcomes() {
    List<SagaOutcome> taken = List.copyOf(outcomes);
    outcomes.clear();
    return taken;
  }

  /**
   * @return the {@code CommandFailed} events committed since the last call, in commit order (022)
   */
  synchronized List<CommandFailed> takeCommandFailures() {
    List<CommandFailed> taken = List.copyOf(commandFailures);
    commandFailures.clear();
    return taken;
  }

  /** Opens {@code opened} as the recording deliveries report into; {@code null} closes it. */
  void record(Recording opened) {
    this.recording = opened;
  }

  /**
   * @return whether this thread is draining
   */
  boolean isDraining() {
    return draining.get();
  }

  /** Forgets everything queued, staged and collected. */
  synchronized void clear() {
    queue.clear();
    staged.clear();
    outcomes.clear();
    commandFailures.clear();
    setAside.clear();
  }

  /**
   * @return the commands given up on, for an operator (023)
   */
  SetAsideCommands setAsideCommands() {
    return setAside;
  }

  /**
   * Queues a command an operator redelivered (023); the next drain delivers it with a fresh attempt
   * count.
   */
  synchronized void redeliver(SetAsideCommands.Entry entry) {
    queue.add(new QueuedCommand(entry.command(), entry.metadata()));
  }

  /**
   * Delivers everything queued, including what the deliveries queue in turn; returns at once on a
   * thread that is already draining.
   *
   * @throws IllegalStateException after more than {@code maxDeliveries} deliveries
   */
  void drain(EventReceiver events, CommandReceiver commands) {
    if (draining.get()) {
      return;
    }
    draining.set(true);
    try {
      drainQueue(events, commands);
    } finally {
      draining.set(false);
    }
  }

  /**
   * Delivers every scheduled message due at {@code now}, earliest first, each followed by a {@link
   * #drain}, until none is due ({@code specs/017-saga-deadlines} contracts/fixture.md): deadlines
   * to the event receiver, scheduled commands to the command receiver. Returns at once on a thread
   * that is already draining.
   */
  void deliverDue(EventReceiver events, CommandReceiver commands, Supplier<Instant> now) {
    if (draining.get()) {
      return;
    }
    draining.set(true);
    try {
      drainQueue(events, commands);
      int deliveries = 0;
      Optional<ScheduledMessages.Due> due;
      while ((due = scheduled.takeDue(now.get())).isPresent()) {
        ScheduledMessage message = due.get().message();
        if (++deliveries > maxDeliveries) {
          throw new IllegalStateException(
              "more than "
                  + maxDeliveries
                  + " scheduled messages came due at "
                  + now.get()
                  + "; does a timeout step keep re-arming its deadline with no duration?; last: "
                  + message.payload().getClass().getName());
        }
        SagaMetadata metadata = due.get().metadata();
        if (message.kind() == MessageKind.COMMAND) {
          deliverCommand(
              commands, new OutgoingCommand(message.commandId(), message.payload()), metadata);
        } else {
          report(events.receive(new EventDelivery(message.payload(), null, metadata)));
        }
        drainQueue(events, commands);
      }
    } finally {
      draining.set(false);
    }
  }

  private void drainQueue(EventReceiver events, CommandReceiver commands) {
    int deliveries = 0;
    Object next;
    while ((next = poll()) != null) {
      if (++deliveries > maxDeliveries) {
        throw new IllegalStateException(
            "more than "
                + maxDeliveries
                + " messages were delivered for one"
                + " event; do two sagas keep triggering each other?; last: "
                + typeOf(next));
      }
      if (next instanceof QueuedCommand queued) {
        deliverCommand(commands, queued.command(), queued.metadata());
      } else {
        report(events.receive((EventDelivery) next));
      }
    }
  }

  private String typeOf(Object queued) {
    Object payload =
        queued instanceof QueuedCommand command
            ? command.command().command()
            : ((EventDelivery) queued).event();
    return domainTypes.messageName(payload.getClass());
  }

  private void report(HandlingReport report) {
    Recording open = recording;
    if (open != null) {
      open.report(report);
    }
  }

  /**
   * Delivers {@code command} until it is handled or given up on; records a give-up and reports it
   * to the runtime, which hands a saga's to the saga and announces any other as {@link
   * CommandFailed}.
   */
  private void deliverCommand(
      CommandReceiver commands, OutgoingCommand command, SagaMetadata metadata) {
    Optional<RetryPolicy> declared =
        domainTypes.commandRetry(command.command().getClass()).stream().findFirst();
    int maxAttempts = declared.map(RetryPolicy::maxAttempts).orElse(outboxCommandAttempts);
    List<Class<? extends Throwable>> retryOn =
        declared
            .map(policy -> List.<Class<? extends Throwable>>of(policy.retryOn()))
            .orElse(List.of());
    for (int attempt = 1; ; attempt++) {
      RuntimeException failure = attempt(commands, command, metadata);
      if (failure == null) {
        setAside.consumed(command.commandId().value(), now.get());
        return;
      }
      Recording open = recording;
      if (open != null) {
        open.commandFailed(failure);
      }
      ClassifiedFailure classified = classifiers.classify(failure, retryOn);
      boolean isFinal = classified.classification() == FailureClassification.FINAL;
      if (!isFinal && attempt < maxAttempts) {
        int failed = attempt;
        declared.ifPresent(policy -> retryPause.accept(waitAfter(policy, failed)));
        continue;
      }
      FailureClassification classification =
          isFinal ? FailureClassification.FINAL : FailureClassification.EXHAUSTED;
      CommandSetAside givenUp =
          new CommandSetAside(
              command.command().getClass(),
              command.commandId(),
              classification,
              failure.getClass().getName(),
              attempt);
      if (open != null) {
        open.setAside(givenUp);
      }
      CommandFailure report =
          new CommandFailure(
              command.commandId(),
              classification,
              failure.getClass().getName(),
              attempt,
              classified.causes());
      AtomicReference<CommandFailureReaction> reaction =
          new AtomicReference<>(CommandFailureReaction.UNKNOWN);
      try {
        commands.receiveFailure(report, (transaction, handled) -> reaction.set(handled));
      } catch (UnsupportedOperationException noReceiver) {
        if (command.commandId().sagaScoped()) {
          throw noReceiver;
        }
        // A receiver without receiveFailure: the command is only set aside, as the relay does.
      }
      setAside.setAside(
          command, metadata, givenUp, failureMessage(failure), reaction.get(), now.get());
      return;
    }
  }

  /** The failure's message, cut to what a stored delivery failure keeps. */
  private static String failureMessage(RuntimeException failure) {
    String message = failure.getMessage();
    return message != null && message.length() > DeliveryFailure.MAX_MESSAGE_LENGTH
        ? message.substring(0, DeliveryFailure.MAX_MESSAGE_LENGTH)
        : message;
  }

  /**
   * @return a declared budget's wait after {@code attempts} failed attempts: {@code min(initial *
   *     multiplier^(attempts-1), cap)}, as the in-memory transport computes it
   */
  private static Duration waitAfter(RetryPolicy policy, int attempts) {
    long cap =
        policy.maxBackoffMillis() == 0 ? policy.initialBackoffMillis() : policy.maxBackoffMillis();
    double millis = policy.initialBackoffMillis() * Math.pow(policy.multiplier(), attempts - 1);
    return Duration.ofMillis(millis >= cap ? cap : (long) millis);
  }

  /**
   * @return the failure of one delivery of {@code command}, or {@code null} if it was handled
   */
  private RuntimeException attempt(
      CommandReceiver commands, OutgoingCommand command, SagaMetadata metadata) {
    interceptor.deliveringOutbox(true);
    try {
      commands.receive(
          new OutboxCommand(command.commandId(), command.command(), transaction -> {}, metadata));
      return null;
    } catch (RuntimeException failure) {
      return failure;
    } finally {
      interceptor.deliveringOutbox(false);
    }
  }

  /** An outbox command, queued with the metadata of the unit of work that sent it (019). */
  private record QueuedCommand(OutgoingCommand command, SagaMetadata metadata) {}

  private synchronized Object poll() {
    return queue.poll();
  }
}
