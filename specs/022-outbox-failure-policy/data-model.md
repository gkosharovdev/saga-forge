# Data Model: Failure Policy for Outbox Commands

**Feature**: `specs/022-outbox-failure-policy` | **Date**: 2026-12-05 | Research: [research.md](research.md)

Packages are under `io.github.gkosharovdev.sagaforge`. "New" types are public unless marked package-private.

## Core (`saga-forge-core`, zero dependencies)

### `core.failure.FailureClassifier` (new SPI, functional interface)

| Member | Meaning |
|---|---|
| `Optional<FailureVerdict> classify(Throwable failure)` | `FINAL` or `TRANSIENT` with the deciding type, or empty for "no verdict". Never called with an `Error` or `null`. May throw; the composition then skips it (R2). |

### `core.failure.FailureVerdict` (new record)

| Component | Rule |
|---|---|
| `FailureClassification classification` | `FINAL` or `TRANSIENT` only; `EXHAUSTED`/`UNCLASSIFIED` rejected |
| `Class<? extends Throwable> decidingType` | the cause-chain element's class that decided; not `null` |

Factories: `finalBy(Class)`, `transientBy(Class)`.

### `core.failure.ExceptionTypeClassifier` (new, final class, implements `FailureClassifier`)

Built with `ExceptionTypeClassifier.builder().finalOn(Class...).transientOn(Class...).build()`. Immutable. Rejects
`null`, `Error` subtypes, and a type in both lists (`IllegalArgumentException` naming it). `classify` walks the cause
chain outermost first (cycle-safe); the first element that is an instance of a listed type decides; at one element a
final match wins. `toString()` lists the types (shown by the Actuator endpoint).

### `core.failure.FailureClassifiers` (new, final class; the composition)

| Member | Meaning |
|---|---|
| `static FailureClassifiers none()` | markers and `retryOn` only: today's behaviour |
| `static FailureClassifiers of(List<FailureClassifier>)` | ordered, defensive copy; `null` elements rejected |
| `ClassifiedFailure classify(Throwable failure, Collection<Class<? extends Throwable>> retryOn)` | R2's order: `Error` → `NONE`; classifiers; markers; `retryOn`; `NONE` |
| `ClassifiedFailure classify(Throwable failure)` | same with no `retryOn` |
| `List<FailureClassifier> classifiers()` | unmodifiable, in order |

Thread-safe and immutable. Logs a throwing classifier through `System.Logger`
(`io.github.gkosharovdev.sagaforge.failure`), message `saga.failure.classifier.failed classifier=<class>`.

### `core.failure.ClassifiedFailure` (new record) and `ClassificationSource` (new enum)

| Component | Rule |
|---|---|
| `FailureClassification classification` | `FINAL`, `TRANSIENT` or `UNCLASSIFIED` (never `EXHAUSTED`: counted by the caller) |
| `ClassificationSource source` | `CLASSIFIER`, `MARKER`, `RETRY_ON`, `NONE` |
| `FailureCauses causes` | the chain, with `decidingType` set unless `source == NONE` |

### `core.failure.FailureCauses` (new record)

| Component | Rule |
|---|---|
| `List<String> types` | fully qualified class names, outermost first, 1 to 16 entries, unmodifiable |
| `boolean truncated` | the chain went on past the bound or hit a cycle |
| `String decidingType` | nullable; when set, one of `types` |

Factories: `of(Throwable failure, Class<?> decidingType)`, `unknown(String causeType)` (one type, not truncated, no
decider; for values written before 022). `outermost()` returns `types.get(0)`.

### `core.failure.FailureClassification` (changed)

`of(Throwable)` unchanged in behaviour; its Javadoc points at `FailureClassifiers.none()` as the composition-aware
equivalent. No new constants.

### `core.annotation.Command` (changed)

| Member | Rule |
|---|---|
| `RetryPolicy[] retry() default {}` (new) | empty: transport default; one element: the command's budget; more: scanner error R34. Only with `delivery = OUTBOX` (R34). `maxTotalRetryBackoff` not applied. |

`RetryPolicy` Javadoc: "Used as the value of `SagaStep.retry()` and `Command.retry()`"; its classification paragraph
names classifiers first.

### `core.spi.CommandFailure` (changed record)

Adds component `FailureCauses causes` after `causeType`; invariant `causes.outermost().equals(causeType)`. The 012
four-argument constructor remains (gives `FailureCauses.unknown(causeType)`).

### `core.spi.SagaFailure` (changed record)

Adds component `FailureCauses causes` (last); same invariant and compatibility constructor. Feeds
`CompensationTrigger.failure()` and `SagaFailed`'s trigger.

### `core.outcome.OutcomeTrigger` (changed record)

Adds component `FailureCauses causes` (nullable when the trigger has no failure, as `causeType` is); compatibility
constructors kept.

### `core.command.CommandFailed` (new record, a framework event)

| Component | Rule |
|---|---|
| `String eventId` | `commandId.value() + ":FAILED"` |
| `CommandId commandId` | the failed command's identity; `keyed()` tells whether the sender can recompute it (021) |
| `String commandType` | from the identity |
| `FailureClassification classification` | `FINAL` or `EXHAUSTED` |
| `FailureCauses causes` | never `null` |
| `int attempts` | at least 1 |
| `Instant failedAt` | the report's time |

No payload, no message, no metadata (spec D6). Not a `@DomainEvent`; the runtime hands it to no saga.

### `core.spi.CommandReceiver` (Javadoc only)

`receiveFailure` is now called for every given-up outbox command, saga-scoped or not; the default still runs only the
set-aside callback.

## Runtime (`saga-forge-runtime`)

| Type | Change |
|---|---|
| `SagaRuntime.Builder` | `failureClassifier(FailureClassifier)` (repeatable, call order), `failureClassifiers(FailureClassifiers)` (replaces), `commandFailedEvents(boolean)` (default `true`) |
| `internal.FailureClassifier` | deleted; callers use `EngineSettings.failureClassifiers()` |
| `internal.AttemptLoop`, `RecordCompensationFailure`, `RecordFailure` | classify through `FailureClassifiers`; build `SagaFailure` with `causes` |
| `internal.CommandFailureHandler` | not saga-scoped → `ReportCommandFailure` (new, package-private `Work`) |
| `internal.UnitOfWork` / `WorkContext` | the single `outcome` slot becomes "framework event" (an outcome or a `CommandFailed`), appended last to `events` and `recordedEvents`; `WorkContext.announce(CommandFailed)` |
| `internal.EventRouter` | a delivered `CommandFailed` → empty `HandlingReport`, like `SagaOutcome` |
| `internal.Diagnostics`, `SagaInstrumentation` | `source`/`decidedBy` attributes; `saga.command.failed` diagnostic |
| `internal.StartupChecks` | none new (R34 is the scanner's) |

### Scanner (`core.scanner`)

Rule **R34**: on a `@Command` type, `retry.length <= 1`; `retry.length == 1` requires `delivery = OUTBOX`; the element
passes R19's value checks; error texts name the command type and say "R34".

## In-memory transport (`saga-forge-transport-inmemory`)

| Type | Change |
|---|---|
| `TransportSettings` | `commandRetry(Map<String, CommandRetrySettings>)` (class name → override), default empty |
| `CommandRetrySettings` (new public record) | `maxAttempts ≥ 1`, `initialBackoff ≥ 0`, `multiplier ≥ 1.0`, `maxBackoff` (zero → `initialBackoff`) |
| `InMemoryTransport.Builder` | `failureClassifier(...)`, `failureClassifiers(...)` |
| `internal.CommandRetryBudgets` (new, package-private) | property → annotation → global, cached per class; exposes `budgetFor(Class)` and `retryOn(Class)` |
| `internal.Relay` | `commandFailed` classifies via `FailureClassifiers` with the budget's `retryOn`, retries by the budget, reports every command (saga-scoped or not) when a `CommandReceiver` is present; unreadable commands reported `FINAL` |
| `internal.OrderingKeys` | `CommandFailed` → no ordering key |
| `internal.TransportInstrumentation` | span/counter attributes (R12) |

## Postgres (`saga-forge-storage-postgres`)

- `migration/V7__failure_causes.sql`: `ALTER TABLE saga_instance ADD COLUMN failure_causes JSONB;`
  `ALTER TABLE saga_lifecycle_history ADD COLUMN failure_causes JSONB;`
- `schema.sql`, `schema-upgrade-022.sql`, `schema-levels/V7.json` (regenerated by `SchemaSnapshotTest`).
- `SagaInstanceRows`: `bindFailure` writes `failure_causes` as `{"types": [...], "truncated": b, "decidingType": s}`;
  read with `NULL` → `FailureCauses.unknown(failure_cause_type)`. `pending_retry` and `compensation_trigger` JSON gain
  a `causes` object (absent → `unknown`).
- `PostgresSchema.versions()` gains 7.

## Starter (`saga-forge-spring-boot-starter`)

| Type | Change |
|---|---|
| `SagaForgeProperties.Failures` (new nested) | `saga-forge.failures.final-types`, `transient-types` (`List<Class<? extends Throwable>>`), `resilience4j.enabled` (default `true`) |
| `TransportProperties` | `commands` (`Map<String, CommandRetryProperties>`: `max-attempts`, `initial-backoff`, `multiplier`, `max-backoff`) |
| `SagaForgeProperties` | `command-failed-events.enabled` (default `true`) |
| `failure.SagaForgeFailureConfiguration` (new) | builds one `FailureClassifiers` bean: the property's `ExceptionTypeClassifier` first (if any type is listed), then `FailureClassifier` beans in `@Order`; backs off for an application `FailureClassifiers` bean; passed to the runtime and the transport |
| `failure.Resilience4jFailureConfiguration` (new) | `@ConditionalOnClass(CallNotPermittedException)`, registers `Resilience4jFailureClassifier` (package-private) at `Ordered.LOWEST_PRECEDENCE` |
| `runtime.SagaModelCollector` / startup | fails when a `transport.commands` key is not an outbox command of the model |
| `host.SpringHandlerInstanceProvider.verify` | resolves the bean and rejects a non-instance (R9) |
| `events.ApplicationEventPublishingOutbox` | `wrap(outbox, publisher)`; dispatcher-preserving variant; refusal for other `core.spi` roles (R10) |
| `actuator.SagaForgeEndpoint` | `failures` object (R12) |

## Fixture (`saga-forge-test`) and Spring test mode (`saga-forge-spring-boot-test`)

| Type | Change |
|---|---|
| `SagaFixture.Builder` | `failureClassifier(...)`, `failureClassifiers(...)`, `commandFailedEvents(boolean)` |
| `LoopBackTransport` | classification via `FailureClassifiers`, declared budgets, every command failure reported |
| `EventResult` | `commandFailures()` → `List<CommandFailed>` |
| `Then` | `expectCommandFailed(Class<?> commandType)`, `expectCommandFailed(Class<?>, FailureClassification)`, `expectNoCommandFailed()` |
| `InMemorySagaInfrastructure` | passes the classifiers; test mode collects them from the context as the starter does |

## State transitions

Relay, per outbox command delivery failure (`k` = attempts so far, `B` = the command's budget):

```text
failure ──classify(failure, B.retryOn)──► FINAL ─────────────────────────────► report(FINAL)
                                     ├──► TRANSIENT/UNCLASSIFIED, k < B.max ──► recordFailure(due = now + B.wait(k))
                                     └──► TRANSIENT/UNCLASSIFIED, k ≥ B.max ──► report(EXHAUSTED)
report ──► receiver present? ── no ─► setAside (today's path)
                         └─ yes ─► receiveFailure ─► saga-scoped: 012 reaction (+ setAside, one tx)
                                                  └─ else: setAside + CommandFailed (one tx; event only if enabled)
```

## Design review (Effective Java, Clean Code, SOLID)

Applied to the types above; the `effective-java`, `clean-code-java` and `solid-design-review` skills are proposed for
`/speckit-implement` (AGENTS.md) and were applied here from their principles.

- **Items 1, 17 (static factories, immutability)**: every new value is a record or an immutable final class with
  static factories (`finalBy`, `of`, `none`, `unknown`); lists are copied unmodifiable.
- **Item 64/Interface segregation**: `FailureClassifier` has one method; composition lives in `FailureClassifiers`,
  not in the SPI. **Open/closed**: new policies are new classifiers; the composition is not edited.
- **Item 55 (Optional)**: "no verdict" is `Optional.empty()`, not `null` or an `UNCLASSIFIED` verdict (which would blur
  "this classifier decided unclassified" with "no opinion").
- **Item 50 (defensive copies)**, **Item 49 (check parameters)**: constructors reject `null`, `Error` types and
  contradictory lists.
- **Composition over inheritance**: the dispatcher-preserving outbox wrapper delegates; no class hierarchy is added
  beyond the two-variant wrapper, which is a factory-selected pair of final classes, not a subclass chain.
- **Naming**: `FailureClassifier` (Spring Retry `Classifier`, Spring Batch), `ExceptionTypeClassifier` (Spring Retry's
  `SubclassClassifier`/`BinaryExceptionClassifier`), `FailureCauses`, `CommandFailed` (past-tense event, as
  `SagaFailed`). `FailureVerdict` is the least familiar name (medium); kept because "result"/"classification" are
  already taken by `ClassifiedFailure`/`FailureClassification`.
- **[LSP] accepted concern**: `CommandReceiver.receiveFailure` is now called for non-saga commands; a host receiver that
  overrode it assuming saga scope may see a report with `sagaId() == null`. The Javadoc states it; the runtime is the
  only shipped implementation.
- No Blockers.
