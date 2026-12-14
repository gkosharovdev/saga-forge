package io.github.gkosharovdev.sagaforge.test;

import io.github.gkosharovdev.sagaforge.core.command.CommandFailed;
import io.github.gkosharovdev.sagaforge.core.compensation.CompensationTrigger;
import io.github.gkosharovdev.sagaforge.core.deadline.DeadlineReached;
import io.github.gkosharovdev.sagaforge.core.deadline.OpenDeadline;
import io.github.gkosharovdev.sagaforge.core.failure.FailureClassification;
import io.github.gkosharovdev.sagaforge.core.metadata.SagaMetadata;
import io.github.gkosharovdev.sagaforge.core.operations.MessageListing;
import io.github.gkosharovdev.sagaforge.core.outcome.SagaOutcome;
import io.github.gkosharovdev.sagaforge.core.spi.HandlingOutcome;
import io.github.gkosharovdev.sagaforge.core.spi.SagaFailure;
import io.github.gkosharovdev.sagaforge.core.spi.SagaHandlingResult;
import io.github.gkosharovdev.sagaforge.core.spi.SagaLifecycleEntry;
import io.github.gkosharovdev.sagaforge.core.spi.SagaLifecycleEventKind;
import io.github.gkosharovdev.sagaforge.core.spi.SagaStatus;
import io.github.gkosharovdev.sagaforge.core.spi.StepRecord;
import io.github.gkosharovdev.sagaforge.core.spi.model.DomainTypes;
import io.github.gkosharovdev.sagaforge.core.spi.store.MessageStatus;
import io.github.gkosharovdev.sagaforge.core.spi.store.StoredMessage;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Predicate;

/**
 * Expectations over the event under test ({@code specs/009-saga-test-fixture}
 * contracts/fixture-api.md). Every method returns this object, so calls chain; each throws {@link
 * SagaExpectationError} on a mismatch, with a message naming the instance, the event, the steps
 * that ran and the expected and actual values (FR-014).
 *
 * <p>Expectations about an instance address the one instance the event touched, or the one chosen
 * with {@link #instance(Class, String)}. Command expectations cover the commands handled in
 * committed units of work caused by the event, in order; with a chosen instance, only that
 * instance's commands.
 */
public final class Then {

  private final SagaFixture fixture;
  private final EventResult result;
  private final InstanceView chosen;

  Then(SagaFixture fixture, EventResult result, InstanceView chosen) {
    this.fixture = fixture;
    this.result = result;
    this.chosen = chosen;
  }

  /**
   * Switches the subject to the instance of {@code sagaType} associated with {@code
   * associationValue}.
   */
  public Then instance(Class<?> sagaType, String associationValue) {
    return new Then(fixture, result, fixture.instance(sagaType, associationValue));
  }

  /** The result of the event, for custom assertions. */
  public EventResult result() {
    return result;
  }

  // --- commands
  // --------------------------------------------------------------------------------------------------

  /** Exactly these commands were dispatched, in this order, compared with {@code equals}. */
  public Then expectCommands(Object... expected) {
    List<Object> actual = commands();
    List<Object> wanted = Arrays.asList(expected);
    if (!actual.equals(wanted)) {
      throw fail(
          Messages.expectedActual("expected commands", wanted, "dispatched", actual)
              + Messages.commandCount(wanted.size(), actual.size()));
    }
    return this;
  }

  /** One command per predicate, in order. */
  @SafeVarargs
  public final Then expectCommandsMatching(Predicate<Object>... predicates) {
    List<Object> actual = commands();
    boolean matches = actual.size() == predicates.length;
    for (int i = 0; matches && i < predicates.length; i++) {
      matches = predicates[i].test(actual.get(i));
    }
    if (!matches) {
      throw fail(
          Messages.expectedActual(
              "expected",
              predicates.length + " commands matching the predicates," + " in order",
              "dispatched",
              actual));
    }
    return this;
  }

  /** No command was dispatched. */
  public Then expectNoCommands() {
    List<Object> actual = commands();
    if (!actual.isEmpty()) {
      throw fail(Messages.expectedActual("expected commands", "[]", "dispatched", actual));
    }
    return this;
  }

  /** At least one dispatched command is a {@code type} matching {@code predicate}. */
  public <T> Then expectCommand(Class<T> type, Predicate<? super T> predicate) {
    List<Object> actual = commands();
    boolean found = actual.stream().filter(type::isInstance).map(type::cast).anyMatch(predicate);
    if (!found) {
      throw fail(
          Messages.expectedActual(
              "expected a command",
              type.getSimpleName() + " matching the predicate",
              "dispatched",
              actual));
    }
    return this;
  }

  // --- handling
  // --------------------------------------------------------------------------------------------------

  /** Some saga instance handled the event (FR-007). */
  public Then expectHandled() {
    if (result.unhandled()) {
      throw fail("  expected the event to be handled, but no saga instance handled it\n");
    }
    return this;
  }

  /** No saga instance handled the event: no saga type reacts to it, or none correlates. */
  public Then expectUnhandled() {
    if (!result.unhandled()) {
      throw fail("  expected the event to be unhandled, but it was handled\n");
    }
    return this;
  }

  /**
   * The subject's handling outcome ({@code WAITING}, {@code COMPLETED}, {@code DUPLICATE}, ...).
   */
  public Then expectOutcome(HandlingOutcome outcome) {
    HandlingOutcome actual = handling().outcome();
    if (actual != outcome) {
      throw fail(Messages.expectedActual("expected outcome", outcome, "actual", actual));
    }
    return this;
  }

  /** The event started the subject instance. */
  public Then expectStarted() {
    if (!handling().started()) {
      throw fail("  expected the event to start the instance, but it did not\n");
    }
    return this;
  }

  // --- steps and compensations
  // -----------------------------------------------------------------------------------

  /** {@code step} completed in response to the event. */
  public Then expectCompletedStep(String step) {
    List<String> completed = Messages.stepsCompleted(result, subject());
    if (!completed.contains(step)) {
      throw fail(Messages.expectedActual("expected completed step", step, "completed", completed));
    }
    return this;
  }

  /**
   * These compensations ran in response to the event, in this order: the {@code @SagaCompensation}
   * method names, most recently completed step first, also for a saga stored under a declared
   * {@code @Saga(name)}. A compensation that failed is listed as {@code "<method> (failed)"}.
   */
  public Then expectCompensations(String... compensations) {
    List<String> actual = Messages.compensationsRun(fixture, result, subject());
    List<String> wanted = Arrays.asList(compensations);
    if (!actual.equals(wanted)) {
      throw fail(Messages.expectedActual("expected compensations", wanted, "ran", actual));
    }
    return this;
  }

  /**
   * How many times {@code step}'s unit of work ran: the committed step's attempts, or those of the
   * recorded failure when the step failed.
   */
  public Then expectAttempts(String step, int attempts) {
    InstanceView instance = subject();
    StepRecord record = instance.steps().get(step);
    int actual = record == null ? 0 : record.attempts();
    if (actual == 0) {
      actual =
          instance
              .failure()
              .filter(failure -> step.equals(failure.stepName()))
              .map(SagaFailure::attempts)
              .orElse(0);
    }
    if (actual != attempts) {
      throw fail(
          Messages.expectedActual("expected attempts of " + step, attempts, "actual", actual));
    }
    return this;
  }

  // --- status, outcome, failure
  // ----------------------------------------------------------------------------------

  /** The subject's status afterwards. */
  public Then expectStatus(SagaStatus status) {
    SagaStatus actual = subject().status();
    if (actual != status) {
      throw fail(Messages.expectedActual("expected status", status, "actual", actual));
    }
    return this;
  }

  /** The subject is {@code COMPLETED} with {@code outcomeStep} as its {@code @EndSaga} outcome. */
  public Then expectEndedWith(String outcomeStep) {
    InstanceView instance = subject();
    if (instance.status() != SagaStatus.COMPLETED
        || !outcomeStep.equals(instance.outcomeStep().orElse(null))) {
      throw fail(
          Messages.expectedActual(
              "expected",
              "COMPLETED with outcome " + outcomeStep,
              "actual",
              instance.status()
                  + instance.outcomeStep().map(step -> " with outcome " + step).orElse("")));
    }
    return this;
  }

  /** The subject is {@code COMPENSATED}, with {@code triggerStep} recorded as the cause. */
  public Then expectCompensatedAfter(String triggerStep) {
    InstanceView instance = subject();
    String trigger = instance.compensationTrigger().map(CompensationTrigger::stepName).orElse(null);
    if (instance.status() != SagaStatus.COMPENSATED || !triggerStep.equals(trigger)) {
      throw fail(
          Messages.expectedActual(
              "expected",
              "COMPENSATED after " + triggerStep,
              "actual",
              instance.status() + (trigger == null ? "" : " after " + trigger)));
    }
    return this;
  }

  /**
   * The recorded failure has this type and classification: the instance's own, a failed
   * compensation's, or the one that triggered compensation.
   */
  public Then expectFailure(Class<? extends Throwable> type, FailureClassification classification) {
    Optional<SagaFailure> failure = subject().failure();
    boolean matches =
        failure.isPresent()
            && failure.get().causeType().equals(type.getName())
            && failure.get().classification() == classification;
    if (!matches) {
      throw fail(
          Messages.expectedActual(
              "expected failure",
              type.getName() + ", " + classification,
              "actual",
              failure.map(Messages::describe).orElse("none")));
    }
    return this;
  }

  // --- SagaContext
  // -----------------------------------------------------------------------------------------------

  /** The subject's {@code SagaContext} holds {@code value} under {@code key} ({@code equals}). */
  public Then expectContext(String key, Object value) {
    Map<String, Object> context = subject().context();
    Object actual = context.get(key);
    if (!context.containsKey(key) || !Objects.equals(actual, value)) {
      throw fail(
          Messages.expectedActual(
              "expected SagaContext '" + key + "'",
              typed(value),
              "actual",
              context.containsKey(key) ? typed(actual) : "absent"));
    }
    return this;
  }

  /** The subject's {@code SagaContext} holds nothing under {@code key}. */
  public Then expectNoContext(String key) {
    Map<String, Object> context = subject().context();
    if (context.containsKey(key)) {
      throw fail(
          Messages.expectedActual(
              "expected SagaContext '" + key + "'", "absent", "actual", typed(context.get(key))));
    }
    return this;
  }

  // --- deadlines (017)
  // --------------------------------------------------------------------------------------------

  /** The subject has the deadline {@code name} open: started, neither expired nor cancelled. */
  public Then expectOpenDeadline(String name) {
    Map<String, OpenDeadline> open = subject().openDeadlines();
    if (!open.containsKey(name)) {
      throw fail(Messages.expectedActual("expected open deadline", name, "open", open.keySet()));
    }
    return this;
  }

  /** The subject does not have the deadline {@code name} open. */
  public Then expectNoOpenDeadline(String name) {
    Map<String, OpenDeadline> open = subject().openDeadlines();
    if (open.containsKey(name)) {
      throw fail(
          Messages.expectedActual(
              "expected deadline '" + name + "'", "closed", "open until", open.get(name).dueAt()));
    }
    return this;
  }

  /**
   * In this result, the deadline {@code name} came due and its {@code @DeadlineExpired} step ran.
   */
  public Then expectDeadlineExpired(String name) {
    if (deadlineOutcomes(name).stream().noneMatch(outcome -> outcome != HandlingOutcome.IGNORED)) {
      throw fail(
          Messages.expectedActual(
              "expected deadline '" + name + "'",
              "expired",
              "delivered with",
              deadlineOutcomes(name)));
    }
    return this;
  }

  /**
   * In this result, the deadline {@code name} came due but was ignored: the instance was no longer
   * waiting on it.
   */
  public Then expectDeadlineIgnored(String name) {
    if (!deadlineOutcomes(name).contains(HandlingOutcome.IGNORED)) {
      throw fail(
          Messages.expectedActual(
              "expected deadline '" + name + "'",
              "ignored",
              "delivered with",
              deadlineOutcomes(name)));
    }
    return this;
  }

  /**
   * Outcomes of this result's deliveries of the deadline {@code name}, for the subject if there is
   * one.
   */
  private List<HandlingOutcome> deadlineOutcomes(String name) {
    Optional<String> sagaId = trySubject().map(InstanceView::sagaId);
    return result.reports().stream()
        .filter(
            report ->
                report.event() instanceof DeadlineReached reached
                    && reached.deadlineName().equals(name)
                    && sagaId.map(id -> id.equals(reached.sagaId())).orElse(true))
        .flatMap(report -> report.results().stream())
        .map(SagaHandlingResult::outcome)
        .toList();
  }

  // --- outcome events
  // --------------------------------------------------------------------------------------------

  /**
   * Exactly one outcome event was committed ({@code specs/011-saga-outcome-events}), for the chosen
   * instance if one was chosen, and it is a {@code type} matching {@code predicate}.
   */
  public <T extends SagaOutcome> Then expectOutcomeEvent(
      Class<T> type, Predicate<? super T> predicate) {
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(predicate, "predicate");
    List<SagaOutcome> actual = outcomeEvents();
    boolean matches =
        actual.size() == 1
            && type.isInstance(actual.get(0))
            && predicate.test(type.cast(actual.get(0)));
    if (!matches) {
      throw fail(
          Messages.expectedActual(
              "expected one outcome event",
              type.getSimpleName() + " matching the predicate",
              "committed",
              actual));
    }
    return this;
  }

  /**
   * Exactly one outcome event was committed, for the chosen instance if one was chosen, and it is a
   * {@code type}.
   */
  public Then expectOutcomeEvent(Class<? extends SagaOutcome> type) {
    return expectOutcomeEvent(type, outcome -> true);
  }

  /**
   * No outcome event was committed, for the chosen instance if one was chosen: no instance ended.
   */
  public Then expectNoOutcomeEvent() {
    List<SagaOutcome> actual = outcomeEvents();
    if (!actual.isEmpty()) {
      throw fail(Messages.expectedActual("expected outcome events", "[]", "committed", actual));
    }
    return this;
  }

  // --- outbox commands given up on (020)
  // ---------------------------------------------------------------------------------------------

  /**
   * No outbox command was given up on, whichever sent it: every one was handled within its attempts
   * ({@code specs/020-spring-context-tests} FR-017a).
   */
  public Then expectNoCommandSetAside() {
    List<CommandSetAside> actual = result.setAside();
    if (!actual.isEmpty()) {
      throw fail(
          Messages.expectedActual(
              "expected commands given up on",
              "[]",
              "given up on",
              actual.stream().map(CommandSetAside::describe).toList()));
    }
    return this;
  }

  /**
   * An outbox command of {@code commandType} was given up on with {@code classification}, whichever
   * sent it, a saga or application code outside any saga ({@code specs/020-spring-context-tests}
   * FR-017a).
   *
   * @param classification {@code FINAL} (a {@code FinalFailure}) or {@code EXHAUSTED} (every
   *     attempt failed)
   * @throws IllegalArgumentException if an argument is {@code null}, or {@code classification} is
   *     neither {@code FINAL} nor {@code EXHAUSTED}
   */
  public Then expectCommandSetAside(Class<?> commandType, FailureClassification classification) {
    if (commandType == null || classification == null) {
      throw new IllegalArgumentException("commandType and classification must not be null");
    }
    if (classification != FailureClassification.FINAL
        && classification != FailureClassification.EXHAUSTED) {
      throw new IllegalArgumentException(
          "a command is given up on as FINAL or EXHAUSTED, not " + classification);
    }
    List<CommandSetAside> actual = result.setAside();
    boolean found =
        actual.stream()
            .anyMatch(
                setAside ->
                    setAside.commandType().equals(commandType)
                        && setAside.classification() == classification);
    if (!found) {
      throw fail(
          Messages.expectedActual(
              "expected given up on",
              commandType.getSimpleName() + " (" + classification + ")",
              "given up on",
              actual.stream().map(CommandSetAside::describe).toList()));
    }
    return this;
  }

  /**
   * An operator discarded an outbox command of {@code commandType} that the fixture had given up
   * on, so it is never delivered again ({@code specs/023-message-operations}); looked up across
   * every command given up on since the fixture was created or reset, not only this action's.
   *
   * @throws IllegalArgumentException if {@code commandType} is {@code null}
   */
  public Then expectCommandDiscarded(Class<?> commandType) {
    if (commandType == null) {
      throw new IllegalArgumentException("commandType must not be null");
    }
    List<StoredMessage> kept =
        fixture
            .messages()
            .list(
                MessageListing.builder()
                    .statuses(EnumSet.allOf(MessageStatus.class))
                    .payloadType(DomainTypes.builtIn().messageName(commandType))
                    .limit(MessageListing.MAX_LIMIT)
                    .build())
            .messages();
    if (kept.stream().noneMatch(StoredMessage::isDiscarded)) {
      throw fail(
          Messages.expectedActual(
              "expected discarded",
              commandType.getSimpleName(),
              "kept as",
              kept.stream().map(message -> message.messageId() + " " + message.status()).toList()));
    }
    return this;
  }

  // --- CommandFailed (022)
  // ---------------------------------------------------------------------------------------------

  /**
   * A {@code CommandFailed} event was committed for an outbox command of {@code commandType} sent
   * outside any saga ({@code specs/022-outbox-failure-policy}).
   *
   * @throws IllegalArgumentException if {@code commandType} is {@code null}
   */
  public Then expectCommandFailed(Class<?> commandType) {
    if (commandType == null) {
      throw new IllegalArgumentException("commandType must not be null");
    }
    return expectCommandFailed(commandType, null);
  }

  /**
   * A {@code CommandFailed} event was committed for an outbox command of {@code commandType} sent
   * outside any saga, given up on with {@code classification} ({@code
   * specs/022-outbox-failure-policy}).
   *
   * @param classification {@code FINAL} or {@code EXHAUSTED}
   * @throws IllegalArgumentException if an argument is {@code null}, or {@code classification} is
   *     neither {@code FINAL} nor {@code EXHAUSTED}
   */
  public Then expectCommandFailed(Class<?> commandType, FailureClassification classification) {
    if (commandType == null) {
      throw new IllegalArgumentException("commandType must not be null");
    }
    if (classification != null
        && classification != FailureClassification.FINAL
        && classification != FailureClassification.EXHAUSTED) {
      throw new IllegalArgumentException(
          "a command is given up on as FINAL or EXHAUSTED, not " + classification);
    }
    List<CommandFailed> actual = result.commandFailures();
    boolean found =
        actual.stream()
            .anyMatch(
                failed ->
                    failed.commandType().equals(DomainTypes.builtIn().messageName(commandType))
                        && (classification == null || failed.classification() == classification));
    if (!found) {
      throw fail(
          Messages.expectedActual(
              "expected CommandFailed",
              commandType.getSimpleName()
                  + (classification == null ? "" : " (" + classification + ")"),
              "committed",
              actual.stream().map(Then::describe).toList()));
    }
    return this;
  }

  /** No {@code CommandFailed} event was committed ({@code specs/022-outbox-failure-policy}). */
  public Then expectNoCommandFailed() {
    List<CommandFailed> actual = result.commandFailures();
    if (!actual.isEmpty()) {
      throw fail(
          Messages.expectedActual(
              "expected CommandFailed",
              "[]",
              "committed",
              actual.stream().map(Then::describe).toList()));
    }
    return this;
  }

  private static String describe(CommandFailed failed) {
    return failed.commandType()
        + " ("
        + failed.classification()
        + ", "
        + failed.attempts()
        + (failed.attempts() == 1 ? " attempt" : " attempts")
        + ", decided by "
        + failed.causes().decidingType()
        + ")";
  }

  // --- operations (015)
  // ---------------------------------------------------------------------------------------------

  /** The subject was marked resolved by an operator. */
  public Then expectResolved() {
    if (subject().resolution().isEmpty()) {
      throw fail(Messages.expectedActual("expected", "resolved", "actual", "not resolved"));
    }
    return this;
  }

  /**
   * The subject keeps exactly {@code metadata} ({@code specs/019-process-metadata}).
   *
   * @throws IllegalArgumentException if {@code metadata} is {@code null}
   */
  public Then expectMetadata(SagaMetadata metadata) {
    if (metadata == null) {
      throw new IllegalArgumentException("metadata must not be null");
    }
    SagaMetadata actual = subject().metadata();
    if (!actual.equals(metadata)) {
      throw fail(
          Messages.expectedActual(
              "expected",
              new TreeMap<>(metadata.asMap()),
              "actual",
              new TreeMap<>(actual.asMap())));
    }
    return this;
  }

  /**
   * The subject has {@code property} = {@code value} among its associations, the one it started on
   * or one a step added with {@code SagaContext.associateWith} ({@code
   * specs/025-additional-associations}).
   *
   * @throws IllegalArgumentException if {@code property} or {@code value} is {@code null}
   */
  public Then expectAssociation(String property, String value) {
    if (property == null || value == null) {
      throw new IllegalArgumentException("property and value must not be null");
    }
    Map<String, String> actual = subject().associations();
    if (!value.equals(actual.get(property))) {
      throw fail(
          Messages.expectedActual(
              "expected association",
              property + "=" + value,
              "associations",
              new TreeMap<>(actual)));
    }
    return this;
  }

  /** The subject carries no resolution. */
  public Then expectNotResolved() {
    InstanceView instance = subject();
    if (instance.resolution().isPresent()) {
      throw fail(
          Messages.expectedActual(
              "expected", "not resolved", "actual", "resolved by " + instance.resolution().get()));
    }
    return this;
  }

  /**
   * The subject's lifecycle history contains {@code kinds} in this order, other entries between
   * them allowed.
   */
  public Then expectHistory(SagaLifecycleEventKind... kinds) {
    List<SagaLifecycleEventKind> actual =
        subject().history().stream().map(SagaLifecycleEntry::kind).toList();
    int next = 0;
    for (SagaLifecycleEventKind kind : actual) {
      if (next < kinds.length && kinds[next] == kind) {
        next++;
      }
    }
    if (next < kinds.length) {
      throw fail(
          Messages.expectedActual(
              "expected history containing, in order", List.of(kinds), "actual", actual));
    }
    return this;
  }

  // --- internals
  // -------------------------------------------------------------------------------------------------

  private List<SagaOutcome> outcomeEvents() {
    return result.outcomeEvents().stream()
        .filter(outcome -> chosen == null || chosen.sagaId().equals(outcome.sagaId()))
        .toList();
  }

  private List<Object> commands() {
    return result.commands().stream()
        .filter(command -> chosen == null || chosen.sagaId().equals(command.commandId().sagaId()))
        .map(RecordedCommand::command)
        .toList();
  }

  private Optional<InstanceView> trySubject() {
    if (chosen != null) {
      return fixture.current(chosen.sagaId());
    }
    return result.instances().size() == 1
        ? Optional.of(result.instances().get(0))
        : Optional.empty();
  }

  private InstanceView subject() {
    return trySubject()
        .orElseThrow(
            () ->
                fail(
                    result.instances().isEmpty()
                        ? "  the event reached no saga instance\n"
                        : "  the event touched "
                            + result.instances().size()
                            + " instances: "
                            + result.instances().stream().map(InstanceView::describe).toList()
                            + "; choose one with instance(sagaType, associationValue)\n"));
  }

  private SagaHandlingResult handling() {
    Optional<InstanceView> subject = trySubject();
    if (subject.isPresent()) {
      String sagaId = subject.get().sagaId();
      return result.reports().stream()
          .flatMap(report -> report.results().stream())
          .filter(handled -> sagaId.equals(handled.sagaId()))
          .reduce((first, second) -> second)
          .orElseThrow(() -> fail("  the event did not reach " + subject.get().describe() + "\n"));
    }
    if (result.results().size() == 1) {
      return result.results().get(0);
    }
    throw fail(
        result.results().isEmpty()
            ? "  no saga type reacts to the event\n"
            : "  the event has "
                + result.results().size()
                + " results; choose an instance with"
                + " instance(sagaType, associationValue)\n");
  }

  private SagaExpectationError fail(String detail) {
    Optional<InstanceView> subject = trySubject();
    String message = Messages.situation(fixture, result, subject) + detail;
    Optional<Throwable> cause =
        subject.flatMap(
            instance ->
                instance
                    .failure()
                    .flatMap(failure -> result.cause(instance.sagaId(), failure.causeType())));
    return cause
        .map(thrown -> new SagaExpectationError(message.stripTrailing(), thrown))
        .orElseGet(() -> new SagaExpectationError(message.stripTrailing()));
  }

  private static String typed(Object value) {
    return value == null ? "null" : value + " (" + value.getClass().getSimpleName() + ")";
  }
}
