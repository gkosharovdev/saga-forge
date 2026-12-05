---

description: "Task list for 022-outbox-failure-policy"
---

# Tasks: Failure Policy for Outbox Commands

**Input**: Design documents from `/specs/022-outbox-failure-policy/`

**Prerequisites**: [plan.md](plan.md), [spec.md](spec.md), [research.md](research.md), [data-model.md](data-model.md),
[contracts/](contracts/), [quickstart.md](quickstart.md)

**Tests**: included. Every story has an independent test, the contracts list the cases, and AGENTS.md asks for a test
with every new abstraction, written with its first caller. Write each test task before the implementation task it
covers and see it fail first.

**Organization**: the tasks run in this order.
1. Setup: a green baseline, the Resilience4j/Boot 4.1 compatibility check (research R8), dependencies.
2. Foundational: the core failure types and the `causes` component on the report records. Every story classifies a
   failure or records its causes.
3. The stories in spec order:
   - US1, a domain rejection compensates at once (composition in runtime and relay, type-list classifier, cause chain
     persisted in Postgres V7);
   - US2, a retry budget per command (`@Command.retry`, R34, relay budgets, property override);
   - US3, a policy learns that its command failed (`CommandFailed` through the runtime);
   - US4, Resilience4j and handler proxies (starter adapter, advice test, proxy check, recipe, lazy-connection probe);
   - US5, the fixture and the Spring test mode;
   - US6, one bean as outbox and dispatcher.
4. Properties, docs, register, then verification.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: can run in parallel (different files, no dependency on an unfinished task)
- **[Story]**: the user story from spec.md (US1 to US6)

## Path Conventions

| Abbreviation | Path |
|---|---|
| `core…` | `saga-forge-core/src/main/java/io/github/gkosharovdev/sagaforge/core` |
| `core-test…` | `saga-forge-core/src/test/java/io/github/gkosharovdev/sagaforge/core` |
| `rt…` | `saga-forge-runtime/src/main/java/io/github/gkosharovdev/sagaforge/runtime` |
| `rt-test…` | `saga-forge-runtime/src/test/java/io/github/gkosharovdev/sagaforge/runtime` |
| `tr…` | `saga-forge-transport-inmemory/src/main/java/io/github/gkosharovdev/sagaforge/transport/inmemory` |
| `tr-test…` | `saga-forge-transport-inmemory/src/test/java/io/github/gkosharovdev/sagaforge/transport/inmemory` |
| `pg…` | `saga-forge-storage-postgres/src/main/java/io/github/gkosharovdev/sagaforge/storage/postgres` |
| `pg-res…` | `saga-forge-storage-postgres/src/main/resources/io/github/gkosharovdev/sagaforge/storage/postgres` |
| `pg-test…` | `saga-forge-storage-postgres/src/test/java/io/github/gkosharovdev/sagaforge/storage/postgres` |
| `st…` | `saga-forge-spring-boot-starter/src/main/java/io/github/gkosharovdev/sagaforge/spring` |
| `st-test…` | `saga-forge-spring-boot-starter/src/test/java/io/github/gkosharovdev/sagaforge/spring` |
| `sbt…` | `saga-forge-spring-boot-test/src/main/java/io/github/gkosharovdev/sagaforge/spring/test` |
| `sbt-test…` | `saga-forge-spring-boot-test/src/test/java/io/github/gkosharovdev/sagaforge/spring/test` |
| `fx…` | `saga-forge-test/src/main/java/io/github/gkosharovdev/sagaforge/test` |
| `fx-test…` | `saga-forge-test/src/test/java/io/github/gkosharovdev/sagaforge/test` |
| `ex…`, `ex-spring…`, `ex-jm…` | `saga-forge-example/src`, `saga-forge-example-spring/src`, `saga-forge-example-jmolecules/src` |

---

## Phase 1: Setup

**Purpose**: a green starting point, the one compatibility question research left open, and the new dependencies.

- [X] T001 Create branch `022-outbox-failure-policy` from `master`, build once with `mvn -q -DskipTests install`, run `mvn -pl saga-forge-core,saga-forge-runtime,saga-forge-transport-inmemory,saga-forge-test test` and record the passing baseline (test counts) in `specs/022-outbox-failure-policy/quickstart.md` under a new "Baseline" note
- [X] T002 [P] Settle research R8: in a scratch `ApplicationContextRunner` test under `st-test…/failure/`, check whether `resilience4j-spring-boot3` 2.3.0 auto-configuration starts on Spring Boot 4.1; record the result in `specs/022-outbox-failure-policy/research.md` R8 (auto-configuration or hand-registered `resilience4j-spring6` aspect) and delete the scratch test
- [X] T003 Add `io.github.resilience4j:resilience4j-circuitbreaker` and `resilience4j-bulkhead` 2.3.0 as `<optional>true</optional>` dependencies and `resilience4j-spring6` 2.3.0 (plus the choice from T002) as test dependencies in `saga-forge-spring-boot-starter/pom.xml`; put the version in the root `pom.xml` `<dependencyManagement>` as `resilience4j.version`

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: the core failure vocabulary every story uses. Contracts: [failure-classification.md](contracts/failure-classification.md) C1 to C6.

**⚠️ CRITICAL**: no story work starts before this phase is done.

- [X] T004 [P] Write `core-test…/failure/FailureCausesTest.java`: chain order outermost first, bound of 16 sets `truncated`, a cycle sets `truncated`, `decidingType` must be in `types`, `unknown(t)`, null rejection (C6)
- [X] T005 [P] Implement `core…/failure/FailureCauses.java` (record `types`, `truncated`, `decidingType`; `of(Throwable, Class<?>)`, `unknown(String)`, `outermost()`), making T004 pass
- [X] T006 [P] Implement `core…/failure/FailureVerdict.java` (record; `FINAL`/`TRANSIENT` only; `finalBy`, `transientBy`) and `core…/failure/FailureClassifier.java` (functional interface, Javadoc per data-model), with `core-test…/failure/FailureVerdictTest.java`
- [X] T007 [P] Implement `core…/failure/ClassificationSource.java` (enum `CLASSIFIER`, `MARKER`, `RETRY_ON`, `NONE`) and `core…/failure/ClassifiedFailure.java` (record `classification`, `source`, `causes`; never `EXHAUSTED`)
- [X] T008 Write `core-test…/failure/FailureClassifiersTest.java`: each row of C1, a throwing classifier skipped and logged (C2), an `Error` from a classifier propagates, `Error` failures never reach classifiers; and `core-test…/failure/FailureClassifiersParityProperty.java` (jqwik, C3: `none()` equals markers-then-`retryOn` over generated chains with cycles, 1,000 tries)
- [X] T009 Implement `core…/failure/FailureClassifiers.java` (`none()`, `of(List)`, `classify(Throwable)`, `classify(Throwable, Collection)`, `classifiers()`; `System.Logger` named `io.github.gkosharovdev.sagaforge.failure`), making T008 pass; point `core…/failure/FailureClassification.java` Javadoc at it
- [X] T010 [P] Add the `FailureCauses causes` component to `core…/spi/CommandFailure.java`, `core…/spi/SagaFailure.java` and `core…/outcome/OutcomeTrigger.java`, keeping every existing constructor (they pass `FailureCauses.unknown(causeType)`, or `null` for an `OutcomeTrigger` without failure) and the invariant `causes.outermost().equals(causeType)`; extend their existing tests in `core-test…/spi/` and `core-test…/outcome/`
- [X] T011 Run `mvn -pl saga-forge-core,saga-forge-runtime,saga-forge-transport-inmemory,saga-forge-storage-postgres,saga-forge-test -am test` and fix compile breaks from T010 in callers (no behaviour change yet)

**Checkpoint**: core compiles with the new types; every module is green; behaviour unchanged.

---

## Phase 3: User Story 1 - A domain rejection compensates at once (Priority: P1) 🎯 MVP

**Goal**: a domain exception named final by configuration compensates the sender after one attempt, with no Saga Forge type in the domain, and the trigger names the domain type.

**Independent Test**: configure a domain exception as final, make an outbox handler throw it unwrapped and wrapped; the sender compensates after one attempt with `decidingType` = the domain type (spec US1).

### Tests for User Story 1

- [X] T012 [P] [US1] Write `core-test…/failure/ExceptionTypeClassifierTest.java` with every C5 case
- [X] T013 [P] [US1] Write `rt-test…/internal/StepClassificationTest.java`: a classifier calling a step's unmarked exception `TRANSIENT` retries within `@RetryPolicy`; one calling it `FINAL` compensates after a committed unit of work; a classifier contradicting a `FinalFailure` marker wins (spec US1 scenarios 3 and 4); `SagaFailure.causes` filled with source and decider
- [X] T014 [P] [US1] Write `tr-test…/internal/RelayClassificationTest.java`: a configured final type in a handler's cause chain is reported `FINAL` after one attempt; unconfigured unmarked failures still retry to `maxAttempts`; `CommandFailure.causes` lists the chain with the decider (spec US1 scenarios 1 and 2)

### Implementation for User Story 1

- [X] T015 [P] [US1] Implement `core…/failure/ExceptionTypeClassifier.java` (builder `finalOn`/`transientOn`, validation, outermost-first match, final wins at one element, `toString` listing types), making T012 pass
- [X] T016 [US1] Runtime: add `failureClassifiers` to `rt…/internal/EngineSettings.java`; add `failureClassifier(FailureClassifier)` and `failureClassifiers(FailureClassifiers)` to `rt…/SagaRuntime.java` `Builder`; delete `rt…/internal/FailureClassifier.java`; make `rt…/internal/AttemptLoop.java`, `RecordFailure.java` and `RecordCompensationFailure.java` call `FailureClassifiers.classify(failure, policy.retryOn())` and build `SagaFailure` with `causes`, making T013 pass
- [X] T017 [US1] Transport: add `failureClassifier(...)`/`failureClassifiers(...)` to `tr…/InMemoryTransport.java` `Builder`; in `tr…/internal/Relay.java` `commandFailed` classify through the composition and build `CommandFailure` with `FailureCauses`, making T014 pass
- [X] T018 [US1] Telemetry and diagnostics: span attributes `saga_forge.command.classification.source` and `saga_forge.command.deciding_type` and counter attribute `classification.source` in `tr…/internal/TransportInstrumentation.java`; the same for the attempt span in `rt…/internal/SagaInstrumentation.java`; `source=`/`decidedBy=` on `saga.transport.setAside` in `Relay.java` and on step failure entries in `rt…/internal/Diagnostics.java`; assert them in T013/T014
- [X] T019 [US1] Postgres V7: add `pg-res…/migration/V7__failure_causes.sql` (`failure_causes JSONB` on `saga_instance` and `saga_lifecycle_history`), update `pg-res…/schema.sql`, add `pg-res…/schema-upgrade-022.sql`, add 7 to `pg…/PostgresSchema.java` `versions()`, and regenerate `pg-res…/schema-levels/V7.json` with `SchemaSnapshotTest -Dsaga-forge.write-snapshots=true`
- [X] T020 [US1] Codec: in `pg…/SagaInstanceRows.java` write and read `failure_causes` in `bindFailure` and the row mapper, and a `causes` object in `encodePendingRetry`/`failureToPlain` and their decoders; absent or `NULL` → `FailureCauses.unknown(causeType)` (contract F6)
- [X] T021 [US1] Write the container test `pg-test…/FailureCausesContainerTest.java` (`@Tag("container")`): round trip of `causes` on a `FAILED` instance, a history entry, a pending retry and a compensation trigger; rows written by the V6 schema read back as `unknown(causeType)`
- [X] T022 [US1] Example: in `ex-jm…` remove the domain rejection's wrapper (if any) and configure it final with `ExceptionTypeClassifier` in its fixture test and `saga-forge.failures.final-types` in `application.properties` (the property lands in US4's starter work; until then the fixture test alone proves SC-001); assert one handler attempt and the trigger's `decidingType`

**Checkpoint**: US1 works in the fixture-free runtime, the relay and on Postgres; quickstart scenarios 1 and 3 pass.

---

## Phase 4: User Story 2 - Each command retries as long as it deserves (Priority: P1)

**Goal**: an outbox command type declares its own durable retry budget; a property can override it. Contract: [command-retry-budget.md](contracts/command-retry-budget.md).

**Independent Test**: two command types with budgets 8 and 2 under continuous transient failure are attempted 8 and 2 times on their own schedules (spec US2, SC-002).

### Tests for User Story 2

- [X] T023 [P] [US2] Write `core-test…/scanner/CommandRetryRuleTest.java`: each R34 row (two elements, non-outbox, each R19 value check) with "R34" and the type in the message; a valid budget passes; no `maxTotalRetryBackoff` check
- [X] T024 [P] [US2] Write `tr-test…/internal/CommandRetryBudgetsTest.java`: property over annotation over global; unset property fields fall back; cache per class; `retryOn` from the annotation only
- [X] T025 [P] [US2] Write `tr-test…/CommandRetryBudgetAcceptanceTest.java`: budgets 8 and 2 with a controllable clock, due times `min(initial * multiplier^(k-2), cap)`, global backoff unchanged for an undeclared command, a budget's `retryOn` type retried while a classifier-final type is not (spec US2 scenarios 1, 2, 4)

### Implementation for User Story 2

- [X] T026 [US2] Add `RetryPolicy[] retry() default {}` to `core…/annotation/Command.java` and update `core…/annotation/RetryPolicy.java` Javadoc ("value of `SagaStep.retry()` and `Command.retry()`", classifiers first)
- [X] T027 [US2] Implement rule R34 in `core…/scanner/ReflectiveAnnotationScanner.java` (reusing the R19 value checks without the total-backoff check), making T023 pass
- [X] T028 [P] [US2] Add `tr…/CommandRetrySettings.java` (record with validation) and `commandRetry(Map<String, CommandRetrySettings>)` to `tr…/TransportSettings.java`
- [X] T029 [US2] Implement `tr…/internal/CommandRetryBudgets.java` and use it in `tr…/internal/Relay.java` (`commandFailed` and `retryLater`: budget attempts, budget waits, budget `retryOn` into `FailureClassifiers.classify`), making T024 and T025 pass

**Checkpoint**: budgets work in the transport; quickstart scenarios 2 and 4 pass. The starter property arrives in US4's phase (T046).

---

## Phase 5: User Story 3 - A policy learns that its command failed for good (Priority: P1)

**Goal**: a non-saga outbox command that is given up on produces exactly one `CommandFailed` event, delivered through the outbox; a saga-scoped one produces none. Contract: [command-failed-event.md](contracts/command-failed-event.md).

**Independent Test**: a keyed outbox command sent outside a saga fails finally; one `CommandFailed` reaches an application listener with the identity recomputable from type and key (spec US3).

### Tests for User Story 3

- [X] T030 [P] [US3] Write `rt-test…/internal/ReportCommandFailureTest.java`: a non-saga report sets aside and appends one `CommandFailed` last to `events` and `recordedEvents` in one transaction; events off → set-aside only; a failing set-aside rolls both back; a saga-scoped report keeps 012's path and adds no event (F2)
- [X] T031 [P] [US3] Write `rt-test…/internal/CommandFailedRoutingTest.java`: a delivered `CommandFailed` is handed to no saga, gives an empty `HandlingReport`, no `event.ignored` span (F3)
- [X] T032 [P] [US3] Write `tr-test…/CommandFailedAcceptanceTest.java` over the transport and a runtime: keyed non-saga command, `FINAL` → one event with the keyed `CommandId`; `EXHAUSTED` after the budget; unreadable payload → one `FINAL` event; injected report failure → still one event (Property 53, F4); a host `CommandReceiver` that is not the runtime sees non-saga reports and keeps the default set-aside

### Implementation for User Story 3

- [X] T033 [P] [US3] Add `core…/command/CommandFailed.java` (record per data-model; `eventId` = `commandId.value() + ":FAILED"`) and update `core…/spi/CommandReceiver.java` Javadoc (`receiveFailure` for every given-up command; `sagaId()` may be `null`)
- [X] T034 [US3] In `rt…/internal/UnitOfWork.java` and `WorkContext.java` generalise the outcome slot to one framework event (an outcome or a `CommandFailed`) appended last to `events` and `recordedEvents`; add `WorkContext.announce(CommandFailed)`; keep `UnitOfWorkBoundaryTest` green
- [X] T035 [US3] Implement `rt…/internal/ReportCommandFailure.java` (standalone `Work`: run the set-aside callback in the transaction, announce `CommandFailed` when enabled) and route non-saga reports to it from `rt…/internal/CommandFailureHandler.java`; add `commandFailedEvents(boolean)` to `rt…/SagaRuntime.java` `Builder` and `EngineSettings.java`; diagnostic `saga.command.failed` in `Diagnostics.java`, making T030 pass
- [X] T036 [US3] In `rt…/internal/EventRouter.java` treat `CommandFailed` like `SagaOutcome`, making T031 pass
- [X] T037 [US3] In `tr…/internal/Relay.java` report every given-up command when a `CommandReceiver` is present (drop the `sagaScoped` condition from `reportable`), report unreadable commands `FINAL` with `FailureCauses` of the `UnreadableMessageException`; in `tr…/internal/OrderingKeys.java` give `CommandFailed` no ordering key, making T032 pass
- [X] T038 [US3] Write the container test `pg-test…/CommandFailedPostgresContainerTest.java` (`@Tag("container")`): Property 53 over `PostgresMessageStore` with an injected report failure; one event row, message set aside

**Checkpoint**: US1 to US3 deliver the core of the feature; quickstart scenario 5 passes.

---

## Phase 6: User Story 4 - Resilience4j and outbox handlers work together (Priority: P2)

**Goal**: the starter collects classifiers and properties, ships the Resilience4j adapter, proves the advice runs, rejects JDK proxies at startup, and documents the combination. Contract: [starter-integration.md](contracts/starter-integration.md) S1 to S4, S6, S7.

**Independent Test**: in a Spring context with Resilience4j, an open breaker around a handler's call leads to the relay's backoff, not compensation; the advice runs once per handling (spec US4).

### Tests for User Story 4

- [X] T039 [P] [US4] Write `st-test…/failure/SagaForgeFailureConfigurationTest.java` (`ApplicationContextRunner`): property classifier first, beans by `@Order`, Resilience4j last; an application `FailureClassifiers` bean replaces the composition; the same instance reaches runtime and transport; bad entries (unknown class, non-`Throwable`, `Error`, in both lists) fail startup with analysed messages (S1, S2)
- [X] T040 [P] [US4] Write `st-test…/failure/Resilience4jFailureClassifierTest.java`: `CallNotPermittedException` and `BulkheadFullException` (also wrapped) → `TRANSIENT`; anything else no verdict; `saga-forge.failures.resilience4j.enabled=false` and a class path without Resilience4j (`FilteredClassLoader`) register nothing (S3)
- [X] T041 [P] [US4] Write `st-test…/failure/Resilience4jHandlerAdviceTest.java`: a class-proxied `@CommandHandler` bean with `@CircuitBreaker` runs its advice once per handling; with the breaker forced open the relay records a failure with a due time and the saga does not compensate until the budget is spent (spec US4 scenarios 1, 2, 4; SC-005), set up per T002's finding
- [X] T042 [P] [US4] Write `st-test…/host/HandlerProxyStartupTest.java`: a JDK interface proxy of a handler host bean fails startup with S4's description and action; a CGLIB proxy starts; update 020's JDK-proxy case in `sbt-test…/TestModeHandlerProxyTest.java` from "fails at first handling" to "fails at startup"

### Implementation for User Story 4

- [X] T043 [US4] Add `Failures` (`final-types`, `transient-types`, `resilience4j.enabled`) and `command-failed-events.enabled` to `st…/SagaForgeProperties.java`; regenerate configuration metadata
- [X] T044 [US4] Implement `st…/failure/SagaForgeFailureConfiguration.java` (validation, composition, back-off for an application bean) and pass the bean to `st…/runtime/SagaRuntimeConfiguration.java` (`failureClassifiers`, `commandFailedEvents`) and `st…/transport/InMemoryTransportConfiguration.java`; register it in the auto-configuration imports; add a failure analyzer entry for its errors, making T039 pass
- [X] T045 [US4] Implement `st…/failure/Resilience4jFailureConfiguration.java` and package-private `Resilience4jFailureClassifier.java` (`@ConditionalOnClass(CallNotPermittedException.class)`, `@Order(Ordered.LOWEST_PRECEDENCE)`), making T040 and T041 pass
- [X] T046 [US4] Add `commands` (`Map<String, CommandRetryProperties>`) to `st…/transport/TransportProperties.java`, map it into `TransportSettings.commandRetry`, and fail startup in `st…/runtime/SagaModelCollector.java` (or the runtime configuration) when a key is not an outbox command of the collected model; test in `st-test…/transport/CommandRetryPropertiesTest.java` (contract "Starter validation")
- [X] T047 [US4] Implement the proxy check in `st…/host/SpringHandlerInstanceProvider.java` `verify` (resolve the bean, `hostType.isInstance`, S4 message), making T042 pass
- [X] T048 [US4] Add the `failures` object to `st…/actuator/SagaForgeEndpoint.java` (classifiers, command budgets with origin, `commandFailedEvents`) with a test in `st-test…/actuator/SagaForgeEndpointFailuresTest.java` (S6)
- [X] T049 [US4] Write `st-test…/LazyConnectionContainerTest.java` (`@Tag("container")`, S7): `LazyConnectionDataSourceProxy` over Hikari for the transaction manager; while a service handler waits before its first statement, record Hikari's active count and `pg_stat_activity` `idle in transaction`; assert the measured result and record it in `specs/022-outbox-failure-policy/research.md` R11
- [X] T050 [US4] Add the recipe "Resilience4j inside a command handler" to `docs/guide/recipes.md` (timeouts, breakers, bulkheads yes; long retries no; total calls = Resilience4j attempts × relay or step attempts; what step `@RetryPolicy` does that Resilience4j cannot; what the handler's transaction holds during a remote call with T049's result; class-based proxies), snippets copied from compiling test code with source file names; amend recipe 4 ("Outbox commands") to say the handler runs in a transaction and link the new recipe
- [X] T051 [US4] Starter README: document the S1 properties, the Resilience4j adapter and the proxy rule in `saga-forge-spring-boot-starter/README.md`; keep `ReadmePropertiesTest` green

**Checkpoint**: quickstart scenario 7 (Resilience4j and proxy parts) passes.

---

## Phase 7: User Story 5 - The same behaviour in tests (Priority: P2)

**Goal**: the saga test fixture and the Spring test mode classify, apply budgets and produce `CommandFailed` as production does (contract F7).

**Independent Test**: a fixture test with a classifier compensates on a listed type; a non-saga outbox command that fails produces one `CommandFailed` expectation (spec US5).

### Tests for User Story 5

- [X] T052 [P] [US5] Write `fx-test…/FixtureFailurePolicyTest.java`: classifier-final type compensates; a declared budget overrides `outboxCommandAttempts` and its waits advance the `FixtureClock`; `expectCommandFailed(type)`, `expectCommandFailed(type, classification)`, `expectNoCommandFailed()`; `commandFailedEvents(false)` (spec US5 scenarios 1 to 3)
- [X] T053 [P] [US5] Extend `fx-test…/OutboxCommandFailureParityTest.java` (or add `FixtureFailurePolicyParityTest.java`) comparing the fixture with a hand-assembled runtime plus `InMemoryTransport` for classification, budgets and `CommandFailed`
- [X] T054 [P] [US5] Write `sbt-test…/TestModeFailurePolicyTest.java`: `FailureClassifier` beans and `saga-forge.failures.*` classify in test mode exactly as in production; a non-saga command's `CommandFailed` reaches an application `@EventListener` and the attached fixture's expectation (spec US5 scenario 4)

### Implementation for User Story 5

- [X] T055 [US5] In `fx…/LoopBackTransport.java` classify through `FailureClassifiers`, apply declared budgets, report every given-up command through `receiveFailure`; in `fx…/SagaFixture.java` `Builder` add `failureClassifier(...)`, `failureClassifiers(...)`, `commandFailedEvents(boolean)`; pass them through `fx…/InMemorySagaInfrastructure.java`
- [X] T056 [US5] Add `commandFailures()` to `fx…/EventResult.java` and the three expectations to `fx…/Then.java` (messages in the style of `expectCommandSetAside`), making T052 and T053 pass
- [X] T057 [US5] In `sbt…/SagaForgeTestAutoConfiguration.java` take the context's `FailureClassifiers` bean (or compose it as the starter does) and `command-failed-events.enabled`, making T054 pass
- [X] T058 [US5] Update `saga-forge-test/README.md` and `saga-forge-spring-boot-test/README.md` with the new builder methods and expectations

**Checkpoint**: quickstart scenario 6 passes.

---

## Phase 8: User Story 6 - One bean can be both outbox and dispatcher (Priority: P3)

**Goal**: the starter's outbox wrapping keeps the `EventDispatcher` role and refuses other combinations (S5, closes G-020-10).

**Independent Test**: a context with one bean implementing `Outbox` and `EventDispatcher` starts and delivers.

- [X] T059 [P] [US6] Write `st-test…/events/ApplicationEventPublishingOutboxWrapTest.java`: outbox only → unchanged wrapper; outbox + dispatcher → wrapper still an `EventDispatcher`, dispatch delegated, runtime assembles and delivers; outbox + `MessageStore` → startup fails with the two-bean message (S5)
- [X] T060 [US6] Implement `ApplicationEventPublishingOutbox.wrap(outbox, publisher)` and the dispatcher-preserving variant in `st…/events/ApplicationEventPublishingOutbox.java`; use it from `st…/events/ApplicationEventsConfiguration.java`; remove the separate-beans workaround from `sbt-test…/TestModeMisconfigurationTest.java` if it only existed for G-020-10, making T059 pass

**Checkpoint**: all six stories are done.

---

## Phase 9: Polish & Cross-Cutting Concerns

- [X] T061 [P] Write Property 52 as `core-test…/failure/ClassificationPrecedenceProperty.java` (jqwik: for generated chains, classifiers and `retryOn`, the result follows C1; steps and relay agree via a shared harness in `rt-test…` and `tr-test…`) and Property 53 as a jqwik property in `tr-test…/CommandFailedExactlyOnceProperty.java`
- [X] T062 [P] Add a `CommandFailed` case to the Modulith interop run of `TransportAcceptanceSuite` in `tr-test…/support/TransportAcceptanceSuite.java` and its starter container subclass (research R13)
- [X] T063 [P] Spring example: a command with its own budget and a policy listening for `CommandFailed` in `ex-spring…/main/java/…`, with a context test in `ex-spring…/test/java/…/CommandFailedPolicyContextTest.java`; `saga-forge-example`'s `OrderProcessingSagaFixtureTest` gains an `ExceptionTypeClassifier` case
- [X] T064 [P] Guide: a page `docs/guide/failure-classification.md` (classifiers, type-list property, precedence, command budgets, cause chain on triggers, `CommandFailed`), snippets from compiling sources; update `docs/guide/limitations.md` with G-022-01 to G-022-06; add the page to `mkdocs.yml` `nav` and `docs/guide/README.md`
- [X] T065 [P] Update `docs/agents/saga-forge/SKILL.md` and `docs/agents/AGENTS-snippet.md` (classification, `@Command.retry`, `CommandFailed`, Resilience4j rule), then run `docs/guide/build-llms-full.sh`
- [X] T066 [P] `.kiro/specs/saga-forge-framework/design.md`: add rule R34 and Properties 52 and 53; revise R19 and Property 29 to name classifiers
- [X] T067 [P] `docs/architecture.md`: a "Failure classification" paragraph (one composition, sources, budgets, `CommandFailed`)
- [X] T068 `.specify/memory/memory.md`: close G-ADOPT-08, G-ADOPT-10, G-ADOPT-11, G-ADOPT-12, G-ADOPT-13 and G-020-10 with dates; update G-ADOPT-17 with T049's result; add G-022-01 to G-022-06 from research; `.specify/memory/roadmap.md`: mark 022 implemented
- [X] T069 `CHANGELOG.md` (Added/Changed, including "non-saga given-up outbox commands now publish `CommandFailed`" and the V7 migration) and the AGENTS.md "Current Status" entry for 022
- [X] T070 Run `mvn spotless:apply`, then `mvn -Pcontainer-tests verify` and `mvn -P release -Dgpg.skip -DskipTests install`; record test counts in AGENTS.md and run every quickstart scenario, noting results in `specs/022-outbox-failure-policy/quickstart.md`

---

## Dependencies & Execution Order

### Phase dependencies

- Setup (T001 to T003) → Foundational (T004 to T011) → stories.
- US1 (Phase 3) needs Foundational. US2 needs Foundational and T017 (the relay already classifies through the
  composition). US3 needs Foundational and T017 (report building with causes). US4 needs US1 (composition wired in
  runtime and transport) and US2 for T046; US5 needs US1 to US3; US6 needs only Setup.
- Polish needs every story it documents or tests.

### Within each story

Tests first and failing, then core types, then runtime/transport, then storage/starter, then docs.

### Parallel opportunities

- Foundational: T004/T006/T007 in parallel; T005 after T004; T010 in parallel with T008/T009.
- US1: T012, T013, T014 in parallel; T015 in parallel with T016.
- US2: T023, T024, T025 in parallel; T028 in parallel with T026/T027.
- US3: T030, T031, T032 in parallel; T033 in parallel with them.
- US4: T039 to T042 in parallel; T050/T051 in parallel once T045 and T049 are done.
- US6 (T059, T060) can run at any time after Setup, in parallel with US1 to US5.
- Polish: T061 to T067 in parallel.

### Parallel example: User Story 1

```text
T012 core-test…/failure/ExceptionTypeClassifierTest.java
T013 rt-test…/internal/StepClassificationTest.java
T014 tr-test…/internal/RelayClassificationTest.java
then T015 ExceptionTypeClassifier ∥ T016 runtime wiring, then T017 relay wiring
```

## Implementation Strategy

### MVP first

Setup, Foundational, then US1: a domain rejection is final by configuration and compensates at once, with the domain
type in the trigger, on Postgres too. That alone removes the adopters' wrapper exceptions (G-ADOPT-08, G-ADOPT-12).

### Incremental delivery

1. US1 → classification (MVP).
2. US2 → per-command budgets (G-ADOPT-10).
3. US3 → `CommandFailed` (G-ADOPT-13).
4. US4 → starter, Resilience4j, proxies, recipe (G-ADOPT-11, G-ADOPT-17 probe).
5. US5 → fixture and test mode.
6. US6 → outbox wrapping (G-020-10), any time.
7. Polish → properties, docs, register, whole build.
