# Implementation Plan: Failure Policy for Outbox Commands

**Branch**: `022-outbox-failure-policy` | **Date**: 2026-12-05 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `specs/022-outbox-failure-policy/spec.md`

## Summary

One classification for every failure: core gains the `FailureClassifier` SPI and its ordered composition
`FailureClassifiers` (classifiers, then markers, then the sender's `retryOn`), which replaces the runtime's internal
marker classifier, the relay's marker walk and the fixture's. Core ships `ExceptionTypeClassifier` so a domain
rejection is final by configuration, matched anywhere in the cause chain. `@Command(delivery = OUTBOX, retry =
@RetryPolicy(...))` gives a command its own durable retry budget (rule R34), overridable per type by property. Failure
reports (`CommandFailure`, `SagaFailure`, so `CompensationTrigger`, and `OutcomeTrigger`) gain `FailureCauses`: the
chain's types and the deciding type; Postgres stores it in a new `failure_causes` column (V7). The relay reports every
given-up command to the runtime; for a non-saga command the runtime sets it aside and announces a `CommandFailed`
framework event in one unit of work, delivered through the outbox like outcome events. The starter collects classifier
beans and a type-list property, adds a Resilience4j adapter (open breaker and full bulkhead transient), rejects JDK
interface proxies of handler beans at startup, keeps an outbox bean's dispatcher role when wrapping it, and probes
lazy connections for outbox handlers. Research: [research.md](research.md).

## Technical Context

**Language/Version**: Java 21 (`maven.compiler.release` 21; CI also on JDK 25)

**Primary Dependencies**: core none (JDK `System.Logger` only); runtime and transport `opentelemetry-api` 1.62.0
(existing); Postgres plain JDBC and Jackson 3 (existing); starter Spring Boot 4.1 (existing) plus **optional**
`io.github.resilience4j:resilience4j-circuitbreaker` and `resilience4j-bulkhead` 2.3.0; `resilience4j-spring6` 2.3.0
test scope only.

**Storage**: Postgres V7 `failure_causes JSONB` on `saga_instance` and `saga_lifecycle_history`; JSON columns embedding
a `SagaFailure` gain a `causes` key. In-memory test stores follow.

**Testing**: JUnit 5, AssertJ, jqwik (Properties 52 and 53, parity), Testcontainers Postgres under
`-Pcontainer-tests`, ArchUnit (`UnitOfWorkBoundaryTest`), `MessageStoreContract`, `TransportAcceptanceSuite` (interop
case), `ApplicationContextRunner` (G-008-04).

**Target Platform**: JVM library, any server runtime.

**Project Type**: multi-module Maven library.

**Performance Goals**: classification adds one pass over the cause chain per configured classifier, only on failures;
budget lookup is cached per command class. No cost on the success path.

**Constraints**: with nothing configured, behaviour equals 0.6.x except that non-saga given-up commands now publish
`CommandFailed` (SC-007); public API changes are additive (new components keep compatibility constructors); Resilience4j
never reaches core, runtime or transport (Principle I).

**Scale/Scope**: core (6 new types, 5 changed), scanner rule R34, runtime (classification callers, one new work,
unit-of-work event slot), transport (budgets, relay reporting), Postgres (V7, codec), starter (two configurations,
properties, proxy check, outbox wrapper, endpoint), fixture and test mode, three examples touched, guide recipe and
page, design.md R34 and Properties 52/53.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Principle | Check | Result |
|---|---|---|
| I. Zero-Dependency Core | `FailureClassifier`, `FailureClassifiers`, `ExceptionTypeClassifier`, `FailureVerdict`, `ClassifiedFailure`, `FailureCauses`, `CommandFailed` use the JDK only (logging through `System.Logger`). Resilience4j is an optional starter dependency; Spring stays in the starter. | Pass |
| II. Annotation-Driven | The command budget is a framework-owned `@Command(retry = @RetryPolicy(...))` attribute, never an alias of a Resilience4j annotation (G-ADOPT-11 (4)); classifiers are an SPI for policies about types the application does not own, which annotations cannot express (a domain exception from another module). | Pass |
| III. Formal Spec Conformance | R34, Properties 52 and 53 added to `.kiro/specs/saga-forge-framework/design.md`; R19/Property 29 revised for classifiers; Properties 29, 35, 38, 39 re-run; parity property proves the default is unchanged. | Pass |
| IV. Explicit, Narrow Scope | No new storage or transport; Resilience4j is an adapter in the starter, as jMolecules is a vocabulary module. Kafka is recorded as a gap (G-022-06). | Pass |
| V. Documentation Hierarchy | Guide recipe "Resilience4j inside a command handler", a classification/budget page, limitations, starter README, `docs/agents`, `llms-full.txt`, `docs/architecture.md` failure paragraph. | Pass |
| Workflow: composition over inheritance | `FailureClassifiers` composes classifiers; the outbox wrapper delegates; no new hierarchy. | Pass |
| Workflow: test an abstraction first | `FailureClassifier` has three concrete implementations (`ExceptionTypeClassifier`, the Resilience4j classifier, a test double) and three callers (runtime, relay, fixture); `CommandFailed` has a producer (`ReportCommandFailure`) and consumers (event router, fixture, Spring listener test). | Pass |
| Workflow: recognisable names | Rated in the table below. | Pass |
| Workflow: design skills before class design | `effective-java`, `clean-code-java`, `solid-design-review` proposed for `/speckit-implement`; principles applied in [data-model.md](data-model.md#design-review-effective-java-clean-code-solid). | Pass (proposed) |

### Names and their familiarity

| Name | Shape | Familiarity | Reference |
|---|---|---|---|
| `FailureClassifier` | SPI | high | Spring Retry `Classifier`/`BinaryExceptionClassifier`, Spring Batch skip/retry classifiers |
| `ExceptionTypeClassifier` | type-list implementation | high | Spring Retry `SubclassClassifier`, Resilience4j `retryExceptions`/`ignoreExceptions` |
| `FailureClassifiers` | composition | high | `DomainTypes` (016), `Collectors`/`Executors` plural-utility naming |
| `FailureCauses` | value | high | "cause chain", `Throwable.getCause()` |
| `CommandFailed` | framework event | high | past-tense event naming, as `SagaFailed` (011), Axon/NServiceBus fault events |
| `ClassificationSource` | enum | medium | descriptive; appears only in diagnostics |
| `FailureVerdict` | value | medium | kept: `Result`/`Classification` are taken (data-model design review) |

Post-design re-check (after data-model and contracts): all rows still pass. One accepted [LSP] concern recorded in the
data model (non-saga reports now reach `CommandReceiver.receiveFailure`).

## Project Structure

### Documentation (this feature)

```text
specs/022-outbox-failure-policy/
├── spec.md
├── plan.md              # this file
├── research.md          # R1 to R14, gaps G-022-01 to G-022-06
├── data-model.md        # types, state transitions, design review
├── quickstart.md        # validation runs
├── contracts/
│   ├── failure-classification.md
│   ├── command-retry-budget.md
│   ├── command-failed-event.md
│   └── starter-integration.md
├── checklists/requirements.md
└── tasks.md             # /speckit-tasks (not created here)
```

### Source Code (repository root)

```text
saga-forge-core/src/main/java/io/github/gkosharovdev/sagaforge/core/
├── failure/FailureClassifier.java, FailureVerdict.java, FailureClassifiers.java   # new
├── failure/ClassifiedFailure.java, ClassificationSource.java, FailureCauses.java  # new
├── failure/ExceptionTypeClassifier.java                                           # new
├── annotation/Command.java (retry), annotation/RetryPolicy.java (Javadoc)
├── command/CommandFailed.java                                                     # new
├── spi/CommandFailure.java, spi/SagaFailure.java, spi/CommandReceiver.java (Javadoc)
├── outcome/OutcomeTrigger.java
└── scanner/…                                                                      # rule R34

saga-forge-runtime/src/main/java/.../runtime/
├── SagaRuntime.java (Builder: failureClassifier(s), commandFailedEvents)
└── internal/AttemptLoop, RecordFailure, RecordCompensationFailure, CommandFailureHandler,
    ReportCommandFailure (new), UnitOfWork, WorkContext, EventRouter, EngineSettings,
    Diagnostics, SagaInstrumentation; FailureClassifier.java deleted

saga-forge-transport-inmemory/src/main/java/.../transport/inmemory/
├── TransportSettings.java, CommandRetrySettings.java (new), InMemoryTransport.java
└── internal/Relay.java, CommandRetryBudgets.java (new), OrderingKeys.java, TransportInstrumentation.java

saga-forge-storage-postgres/src/main/
├── java/.../SagaInstanceRows.java, PostgresSchema.java
└── resources/.../migration/V7__failure_causes.sql, schema.sql, schema-upgrade-022.sql, schema-levels/V7.json

saga-forge-spring-boot-starter/src/main/java/.../spring/
├── SagaForgeProperties.java, transport/TransportProperties.java, transport/InMemoryTransportConfiguration.java
├── failure/SagaForgeFailureConfiguration.java, Resilience4jFailureConfiguration.java,
│   Resilience4jFailureClassifier.java                                             # new
├── runtime/SagaRuntimeConfiguration.java, runtime/SagaModelCollector.java (budget key check)
├── host/SpringHandlerInstanceProvider.java (proxy check)
├── events/ApplicationEventPublishingOutbox.java, events/ApplicationEventsConfiguration.java
└── actuator/SagaForgeEndpoint.java

saga-forge-test/src/main/java/.../test/LoopBackTransport.java, SagaFixture.java, Then.java, EventResult.java,
    InMemorySagaInfrastructure.java
saga-forge-spring-boot-test/src/main/java/.../spring/test/SagaForgeTestAutoConfiguration.java

saga-forge-example-jmolecules/   # domain rejection final by property, no wrapper (SC-001, SC-006)
saga-forge-example-spring/       # a policy listening for CommandFailed; a command with its own budget
saga-forge-example/              # fixture test with an ExceptionTypeClassifier
docs/guide/                      # recipe "Resilience4j inside a command handler", failure classification page
.kiro/specs/saga-forge-framework/design.md   # R34, Properties 52/53, R19/Property 29 revised
.specify/memory/memory.md        # close G-ADOPT-08/-10/-11/-12/-13, G-020-10; update G-ADOPT-17; add G-022-01..06
```

**Structure Decision**: the existing multi-module layout; each change lands in the module that owns the type. No new
module: the Resilience4j adapter is a starter configuration over optional dependencies.

## Implementation order (for /speckit-tasks)

1. Core: `FailureCauses`, `FailureVerdict`, `FailureClassifier`, `ClassifiedFailure`, `ClassificationSource`,
   `FailureClassifiers` (parity property first), `ExceptionTypeClassifier`.
2. Core records: `CommandFailure`, `SagaFailure`, `OutcomeTrigger` gain `causes`; `CommandFailed`; `@Command.retry`
   and scanner R34.
3. Runtime: classification through `FailureClassifiers` (steps, compensation failures); builder methods; Property 52
   tests for steps.
4. Transport: `CommandRetryBudgets`, relay classification and budgets, report every command, unreadable report;
   Property 52 for the relay.
5. Runtime: `ReportCommandFailure`, unit-of-work framework-event slot, event router; Property 53 (in-memory).
6. Postgres: V7, codec, snapshot, container suites (cause-chain round trip, Property 53 on Postgres).
7. Fixture and Spring test mode: classifiers, budgets, `expectCommandFailed`.
8. Starter: properties, `SagaForgeFailureConfiguration`, Resilience4j adapter and advice test, handler proxy check,
   outbox wrapper, budget key check, endpoint, interop `CommandFailed` case, lazy-connection probe.
9. Examples, guide recipe and page, limitations, starter README, `docs/agents`, `llms-full.txt`, architecture,
   design.md, CHANGELOG, AGENTS.md status, memory.md.

Steps 1 to 4 are the MVP for US1 and US2; 5 and 6 complete US3; 7 is US5; 8 covers US4 and US6.

## Complexity Tracking

No constitution violations to justify. Two deliberate deviations from the spec's first draft, recorded in research:
a Postgres migration (V7) is needed after all, because `SagaFailure` lives in columns (R6); and D9 is narrowed to the
`Outbox` + `EventDispatcher` combination, refusing others loudly (R10). The spec is amended to match.
