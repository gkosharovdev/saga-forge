---

description: "Task list for 020-spring-context-tests"
---

# Tasks: Spring Context Tests Without a Database

**Input**: Design documents from `/specs/020-spring-context-tests/`

**Amended 2026-11-30** (spec "Amendments 2026-11-30"): T013, T018, T020, T021, T022, T027 to T029, T039 and T041
changed; T043 and T044 added.

**Prerequisites**: [plan.md](plan.md), [spec.md](spec.md), [research.md](research.md), [data-model.md](data-model.md),
[contracts/](contracts/), [quickstart.md](quickstart.md)

**Tests**: included. Every story has an independent test, and the quickstart names the suites. AGENTS.md asks for a
test with every new abstraction, written together with its first caller.

**Organization**: the tasks run in this order.
1. Setup.
2. The foundational phase: `InMemorySagaInfrastructure`, with `SagaFixture` rebuilt on it, the starter's
   `SagaRuntimeCustomizer`, and the new module's skeleton, auto-configuration, transactions and delivery. Every story
   needs a context that starts in test mode and delivers.
3. The stories in spec order:
   - US1: end to end in the Spring example
   - US2: wiring mistakes
   - US3: expectations
   - US4: time
   - US5: isolation and the annotation path
4. Docs, the register and verification.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: can run in parallel (different files, no dependency on an unfinished task)
- **[Story]**: the user story from spec.md (US1 to US5)

## Path Conventions

| Abbreviation | Path |
|---|---|
| `fx…` | `saga-forge-test/src/main/java/io/github/gkosharovdev/sagaforge/test` |
| `fx-test…` | `saga-forge-test/src/test/java/io/github/gkosharovdev/sagaforge/test` |
| `st…` | `saga-forge-spring-boot-starter/src/main/java/io/github/gkosharovdev/sagaforge/spring` |
| `st-test…` | `saga-forge-spring-boot-starter/src/test/java/io/github/gkosharovdev/sagaforge/spring` |
| `sbt` | `saga-forge-spring-boot-test` |
| `sbt…` | `saga-forge-spring-boot-test/src/main/java/io/github/gkosharovdev/sagaforge/spring/test` |
| `sbt-res` | `saga-forge-spring-boot-test/src/main/resources/META-INF` |
| `sbt-test…` | `saga-forge-spring-boot-test/src/test/java/io/github/gkosharovdev/sagaforge/spring/test` |
| `ex-spring…` | `saga-forge-example-spring/src/test/java/io/github/gkosharovdev/sagaforge/example/spring` |
| `ex-jm…` | `saga-forge-example-jmolecules/src/test/java/io/github/gkosharovdev/sagaforge/example/jmolecules` |

This repository cannot run `SpringExtension` (G-008-04). Its tests start contexts with `SpringApplicationBuilder` or
`ApplicationContextRunner` and the programmatic switch. The annotation path is driven through a hand-made
`TestContextManager` (research R14). Container tests carry `@Tag("container")`.

---

## Phase 1: Setup

**Purpose**: a green baseline, the design skills and an empty module.

- [X] T001 On branch `020-spring-context-tests`, run `mvn -q install` from the repository root and confirm it is green before any change
- [X] T002 Load the `effective-java`, `clean-code-java` and `solid-design-review` skills (AGENTS.md) and keep them applied to every type added below. Read `specs/020-spring-context-tests/research.md` R1–R15 and the three files in `specs/020-spring-context-tests/contracts/`
- [X] T003 Create `sbt/pom.xml` with these settings:
  - artifact `saga-forge-spring-boot-test`, name "Saga Forge Spring Boot Test", description "Runs a Spring Boot application's sagas in a context test over in-memory storage and synchronous delivery"
  - parent `saga-forge`
  - compile dependencies: `saga-forge-spring-boot-starter`, `saga-forge-test`, `spring-boot-autoconfigure`, `spring-tx` and `spring-test`
  - test dependencies: JUnit, AssertJ, `saga-forge-storage-postgres`, `saga-forge-transport-inmemory`, `spring-boot-starter-jdbc`, `spring-modulith-events-core`, `testcontainers-postgresql`, and Actuator for the `sagas` endpoint case
  - BOM imports copied from the starter's POM

  Then add `<module>saga-forge-spring-boot-test</module>` after the starter in the root `pom.xml`. Check that the release profile's `excludeArtifacts` does not exclude the module (FR-024). Run `mvn -q -pl saga-forge-spring-boot-test -am install -DskipTests`

---

## Phase 2: Foundational (blocking prerequisites)

**Purpose**: a context starts in test mode over the fixture's parts and delivers synchronously. All stories build on it.

### `InMemorySagaInfrastructure` and the fixture rebuilt on it (contracts/fixture-and-infrastructure.md, research R4, R10)

- [X] T004 In `fx…/LoopBackTransport.java`, make `drain` and `deliverDue` take an `EventReceiver` and a `CommandReceiver` instead of `SagaRuntime`, and use `runtime.receive(EventDelivery)` semantics on the receiver. Turn `MAX_DELIVERIES` into a constructor argument, keeping the default of 10,000 and the existing message text extended with "; last: <type>". Add a reports sink, a `Consumer<HandlingReport>` set per recording, in place of the current per-call parameter. Make `drain` re-entrant-safe: a nested call on a thread that is already draining returns at once. Update its callers in `fx…/SagaFixture.java`, and keep the behaviour otherwise unchanged
- [X] T005 In `fx…/FixtureTransactions.java`, replace the private participant list with `InMemorySagaInfrastructure.Snapshot`s taken through the infrastructure. In `fx…/FixtureCommandInterceptor.java`, reach the rollback through the infrastructure rather than `FixtureTransactions` directly. Behaviour stays unchanged
- [X] T006 Create `fx…/InMemorySagaInfrastructure.java` (public final) exactly as in contracts/fixture-and-infrastructure.md. It covers:
  - `builder()` with `startingAt`, `checkContextValues`, `outboxCommandAttempts`, `metadataAccessor`, `maxDeliveries` and `aggregates`
  - the accessors `storage`, `contextStore`, `dispatcher` and `outbox`, which are views of one `LoopBackTransport`, and `clock`
  - `customize(SagaRuntime.Builder)`, which sets the interceptor, `retryPause(clock::advance)`, the logger, `saga-N`/`uow-N` ids and recovery off
  - `snapshot()` returning a public nested `Snapshot` with `restore()`, in reverse order, refusing to restore twice
  - `deliverPending`, `deliverDue` and `reset()`

  It holds `FixtureStorage`, `FixtureContextStore`, `ScheduledMessages`, the optional `AggregateStore`, `FixtureCommandInterceptor` and `FixtureLogger`. Write Javadoc under the release build's rules, with no `<h3>` in type comments, and state "for integrations that assemble the runtime themselves; tests use SagaFixture"
- [X] T007 Rewrite `SagaFixture.Builder.build()` in `fx…/SagaFixture.java` over `InMemorySagaInfrastructure`: build the infrastructure, then `SagaRuntime.builder()` with its plug-ins plus `infrastructure.customize(...)`, then start. Make the private constructor take the infrastructure. Run `mvn -q -pl saga-forge-test -am verify` and confirm every existing fixture test is green unchanged, including `FixtureParityTest`, `OutboxCommandFailureParityTest`, `FixtureMetadataTest` and `DurableContextValueContractTest`. This proves the abstraction with its first caller
- [X] T008 [P] Add `fx-test…/InMemorySagaInfrastructureTest.java`. It covers:
  - the builder argument checks, which give `IllegalArgumentException` naming the parameter
  - a snapshot taken, writes to storage, context and scheduled messages, then `restore()` puts all three back, and a second `restore()` throws
  - `deliverPending` past `maxDeliveries` throwing with the last type
  - a re-entrant `deliverPending` returning at once
  - `reset()` clearing state, queues and counters, with the clock back at its start
  - `customize` setting no storage or delivery plug-in, checked by building a runtime without them, which must fail

### Starter extension point (contracts/starter-customizer.md, research R11)

- [X] T009 Create `st…/runtime/SagaRuntimeCustomizer.java` (public `@FunctionalInterface`, `void customize(SagaRuntime.Builder builder)`). In `st…/runtime/SagaRuntimeConfiguration.java`, add `ObjectProvider<SagaRuntimeCustomizer> customizers` to `sagaRuntime(...)` and apply `customizers.orderedStream()` after the existing settings, before `builder.build()`
- [X] T010 [P] Add `st-test…/runtime/SagaRuntimeCustomizerTest.java` (`ApplicationContextRunner` over the starter's in-memory test wiring, as in `OverridesTest`). It covers:
  - two customizers applied in `@Order` order, the second seeing the first's setting (a custom `sagaIds` supplier whose ids appear on started instances)
  - no customizer leaving behaviour unchanged
  - a throwing customizer failing startup through the existing analyzers

  Document the customizer under "Overrides" in `saga-forge-spring-boot-starter/README.md`, and keep `ReadmePropertiesTest` green

### Test-mode activation and assembly (contracts/spring-test-mode.md, research R1–R3, R5–R7, R12)

- [X] T011 Create `sbt…/SagaForgeTestMode.java` (public final, no instances). It has:
  - `BEAN_NAME = "sagaForgeTestMode"`
  - `initializer()`, returning an `ApplicationContextInitializer<ConfigurableApplicationContext>` that registers a marker singleton under `BEAN_NAME` if absent, so applying it twice is harmless
  - `fixture(ApplicationContext)`, returning the context's `SagaFixture` or throwing `IllegalStateException("the Saga Forge test mode is not active in this context ...")`

  Add `sbt…/package-info.java`
- [X] T012 Create `sbt…/SagaForgeTestAutoConfigurationFilter.java`, a package-private `AutoConfigurationImportFilter, BeanFactoryAware`. When the bean factory contains `SagaForgeTestMode.BEAN_NAME`, it drops `PostgresStorageConfiguration`, `ModulithInteropConfiguration`, `InMemoryTransportConfiguration` and `SpringTransactionConfiguration`, compared by class-name strings so the module does not need the storage module. Otherwise it keeps everything. Register it in `sbt-res/spring.factories` under `org.springframework.boot.autoconfigure.AutoConfigurationImportFilter`
- [X] T013 Create `sbt…/InMemoryTransactionManager.java`, package-private and `extends AbstractPlatformTransactionManager`. It holds no resource: `doGetTransaction` returns a holder object, and `doBegin`, `doCommit` and `doRollback` do nothing. `isExistingTransaction` is true while the holder is bound, and suspension is supported. The holder implements `SmartTransactionObject` with a rollback-only flag: `doSetRollbackOnly` sets it, `isRollbackOnly` reads it, `flush` does nothing and `doCleanupAfterCompletion` clears it. Without this, Spring's default `doSetRollbackOnly` throws `IllegalTransactionStateException` when a joined unit of work fails, and the outer commit would not throw `UnexpectedRollbackException` as production does (research R5, FR-008, G-ADOPT-13). Add a class comment citing plan.md for the justified subclass and Spring Batch's `ResourcelessTransactionManager` as precedent
- [X] T014 Create `sbt…/TestTransactionBoundary.java`, a package-private `TransactionBoundary` over a `PlatformTransactionManager`, an `InMemorySagaInfrastructure` and a `SynchronousDelivery` (T016). `begin()` works as follows:
  - It uses `PROPAGATION_REQUIRED`, or `PROPAGATION_REQUIRES_NEW` while `SynchronousDelivery.isDelivering()` on the thread.
  - On the first begin inside a Spring transaction, it acquires the fair serialising lock, with a 10-second `tryLock` that fails with `IllegalStateException` naming both threads. It then takes `infrastructure.snapshot()`, binds it with `TransactionSynchronizationManager.bindResource`, and registers a `TransactionSynchronization` that restores the snapshot when `afterCompletion` reports a rollback, then unbinds and unlocks.

  `current()`, `commit`, `rollback` and `setRollbackOnly` mirror `SpringTransactionBoundary`, and `resource(...)` is always empty (research R5, R7)
- [X] T015 Create `sbt…/TransactionAwareEventDispatcher.java` and `sbt…/TransactionAwareOutbox.java`, both package-private decorators. For each, while `TransactionSynchronizationManager.isSynchronizationActive()`, defer `dispatch` (or `committed(batch)`) to `afterCommit` and drop it on rollback. After a release in `afterCommit`, or at once outside a transaction, call `SynchronousDelivery.deliver()`. `TransactionAwareOutbox` forwards `timing`, `supportsCommands`, `supportsScheduling`, `store`, `cancel` and `observesRecordedEvents` unchanged (research R6)
- [X] T016 Create `sbt…/SynchronousDelivery.java` (package-private). It holds:
  - a thread-local delivering flag with `isDelivering()`
  - a lazily resolved runtime and `EventReceiverCustomizer`s, applied in order
  - `deliver()`, which does nothing until the runtime has started, then runs `infrastructure.deliverPending(customizedReceiver, runtime.commandReceiver())` with the flag set, and does nothing when the flag is already set
  - `deliverDue()` for the clock path

  Add a `SmartLifecycle` with phase `SagaRuntimeLifecycle.PHASE + 1` that calls `deliver()` once after start (research R7, R10, data-model lifecycle)
- [X] T017 Create `sbt…/TestModeBeanCheck.java`, a package-private `SmartInitializingSingleton`. It fails with `SagaForgeConfigurationException` (the description and action of contracts/spring-test-mode.md "Conflicts") when any `StorageProvider`, `SagaContextStore`, `EventDispatcher`, `Outbox` or `MessageStore` bean other than the test mode's exists (research R12)
- [X] T018 Create `sbt…/SagaForgeTestAutoConfiguration.java`: public, `@AutoConfiguration(before = {SpringTransactionConfiguration, PostgresStorageConfiguration, ModulithInteropConfiguration, InMemoryTransportConfiguration, SagaRuntimeConfiguration, ApplicationEventsConfiguration, SpringHostConfiguration})` (use `beforeName` for storage and Modulith classes), with `@ConditionalOnBean(name = SagaForgeTestMode.BEAN_NAME)` and `@ConditionalOnProperty("saga-forge.enabled", matchIfMissing = true)`. It defines:
  - the `InMemorySagaInfrastructure`, with `checkContextValues(true)`, the context's `MetadataAccessor` if any, and `outboxCommandAttempts` from `saga-forge.transport.max-attempts`, bound with `Binder.get(environment).bind("saga-forge.transport", TransportProperties.class)` and falling back to a new `TransportProperties`'s default (research R7, FR-012)
  - its `storage()` and `contextStore()` as beans
  - a `TransactionAwareEventDispatcher` and a `TransactionAwareOutbox`
  - an `InMemoryTransactionManager` (`@ConditionalOnMissingBean(PlatformTransactionManager.class)`)
  - a `TestTransactionBoundary`
  - a `@Primary` `Clock` (the infrastructure's clock)
  - a `SagaRuntimeCustomizer` with `LOWEST_PRECEDENCE` that calls `infrastructure.customize(builder)`
  - the `SynchronousDelivery` and its lifecycle, and `TestModeBeanCheck`
  - a `SagaFixture` bean created lazily from `infrastructure.fixture(runtime)` once the runtime has started

  It logs `saga.testMode storage=in-memory delivery=synchronous transactions=<application|in-memory> clock=<start>` at INFO when the runtime starts (FR-016). Register it in `sbt-res/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
- [X] T019 Create `sbt-test…/app/` test applications: `OrderTestApp`, a `@SpringBootApplication` with a two-step saga, a service command handler and an `@Transactional` service that publishes the start event through `ApplicationEventPublisher`, plus no data source. Then add `sbt-test…/TestModeWiringTest.java`, which uses `SpringApplicationBuilder` with `SagaForgeTestMode.initializer()` and `WebApplicationType.NONE`. It checks:
  - the beans present: test storage, context store, boundary, in-memory transaction manager, clock, `SagaFixture`, and the starter's runtime, gateway, publisher and host SPIs
  - the beans absent: `MessageStore`, `InMemoryTransport`, `TransportLifecycle`, `SchemaInitializer`, the `sagaforge` endpoint
  - the startup log line
  - the same app started without the initializer failing with the starter's "no storage" message (FR-005, FR-006, FR-016)

**Checkpoint**: a context starts in test mode with the real runtime. Stories can begin.

---

## Phase 3: User Story 1 - Run an application's sagas end to end with no database (Priority: P1) 🎯 MVP

**Goal**: application code publishes a start event, and when the call returns the saga has run as far as it can, through real handlers.

**Independent Test**: the Spring example's context test with no data source covers the three order scenarios with the container test's outcomes (quickstart §1, §2).

- [X] T020 [P] [US1] Add `sbt-test…/TestModeDeliveryTest.java` over `OrderTestApp`. It covers:
  - a start published inside an `@Transactional` service completes the saga before the call returns
  - the same service throwing after the publish leaves no instance (FR-008, US1 scenario 4)
  - a start published outside any transaction is delivered at once
  - an outbox command sent from a service inside a transaction is handled only after commit
  - a unit of work during delivery runs in a new transaction (assert it through a handler that reads `TransactionSynchronizationManager.getCurrentTransactionName()` or the boundary's state)
  - a saga that sends events to itself without end fails the call after `maxDeliveries` with the last type (FR-013)
  - an exception thrown by an application listener reaches the caller
  - an outbox command whose handler fails transiently twice is handled on attempt 3 with the default `max-attempts`, and is given up as `EXHAUSTED` after 2 attempts with `saga-forge.transport.max-attempts=2`; a `FinalFailure` is given up after 1 attempt (FR-012)
- [X] T021 [P] [US1] Add `sbt-test…/TestModeTransactionsTest.java`. It covers:
  - (a) with no application transaction manager, the in-memory one is used, and a rollback restores Saga Forge's instances, history, context values and scheduled messages
  - (b) with an application `DataSourceTransactionManager` over an embedded-free stub `DataSource` (a Mockito-free hand double whose connections record every statement, since the manager itself takes a connection to begin) the boundary joins it, no `SchemaInitializer` exists, and Saga Forge prepares or executes no statement on the stub's connections (FR-009; amended 2026-11-30: the manager's own begin does ask for a connection)
  - (d) rollback-only, under both (a) and (b): an `@Transactional` service sends a command outside a saga with immediate delivery, its handler throws, and the service catches the exception and returns normally. The caller gets `UnexpectedRollbackException`, no instance, context value or message of that transaction survives, and the in-memory manager never throws `IllegalTransactionStateException` (FR-008, G-ADOPT-13)
  - (c) two threads placing orders at once both complete, serialised by the lock, and a third thread blocked for more than 10 s (forced through a latch) fails with both thread names (G-020-05)
- [X] T022 [P] [US1] Add `sbt-test…/TestModeModulithTest.java`. With `saga-forge.transport.modulith-interop=true` and Spring Modulith's events core on the class path, the test mode keeps its own log (no `ModulithMessageStore` bean), and an `@ApplicationModuleListener`, or a plain `@EventListener` when Modulith's listener needs a registry, receives the saga's recorded event inside the unit of work (spec edge case). It also covers asynchronous listeners (research R7a, G-020-08):
  - an `@ApplicationModuleListener` policy that sends an outbox command on a saga's event, with a `SyncTaskExecutor` bean named `applicationTaskExecutor` in the test configuration: the command has been handled when the call returns
  - the same policy with the default asynchronous executor: the call returns first, which the test states (a latch the policy releases), so the guide's warning is backed by a test
- [X] T023 [US1] Add `spring-data-keyvalue` (test scope, version from the Spring Data BOM) and `saga-forge-spring-boot-test` (test scope) to `saga-forge-example-spring/pom.xml`. Add `ex-spring…/MapRepositoriesConfiguration.java` (`@TestConfiguration`-style plain `@Configuration` with `@EnableMapRepositories(basePackageClasses = OrderRepository.class)`) (research R13)
- [X] T024 [US1] Add `ex-spring…/OrderApplicationContextTest.java` (no `@Tag("container")`). It starts `OrderApplication` plus `MapRepositoriesConfiguration` through `SpringApplicationBuilder` with `SagaForgeTestMode.initializer()`, `WebApplicationType.NONE` and `--spring.autoconfigure.exclude=` the JDBC data source, the transaction-manager auto-configuration of the data source, Spring Data JDBC repositories and SQL initialisation. It then covers:
  - the three scenarios of `OrderApplicationContainerTest`, with no await or sleep: completed with charge, compensated with refund, failed with `FailedOrders` told exactly once
  - quickstart §2's rollback case through a test-only `@Transactional` bean
  - a timing assertion that the three scenarios take under 2 s after context start (SC-001, SC-002, FR-021)

- [X] T043 [P] [US1] Add `st-test…/ImmediateSendRollbackContainerTest.java` (`@Tag("container")`, Postgres through Testcontainers, `ApplicationContextRunner` as the starter's other container tests). It runs the case of T021 (d) on production wiring: an `@Transactional` service catches a failing immediate-send handler, and its commit throws `UnexpectedRollbackException`. This confirms G-ADOPT-13 for production, and T021 (d) shows the test mode matches it

**Checkpoint**: US1 is the MVP. The Spring example's sagas are tested in a context with no database.

---

## Phase 4: User Story 2 - Catch wiring mistakes without containers (Priority: P1)

**Goal**: a misconfiguration fails a test-mode context with the production explanation.

**Independent Test**: the starter's misconfiguration cases that are not about storage fail identically in test mode (quickstart §3).

- [X] T025 [US2] Add `sbt-test…/TestModeMisconfigurationTest.java`. For each case in `st-test…/diagnostics/MisconfigurationTest.java` that does not concern storage or transport (list them in the class comment), it starts the same misconfigured app in test mode and asserts the identical `FailureAnalysis` description and action, obtained through the starter's analyzers as `MisconfigurationTest` does. The cases are an invalid saga, a command handler host with no bean, several runtimes and an invalid property. It also covers:
  - an application `StorageProvider` bean and an application `Outbox` bean, each failing with the FR-011 description and action
  - an `EventReceiverCustomizer` bean still being applied, checked by a decorator that counts deliveries
  - `saga-forge.storage.type=postgres` with the Postgres module on the test class path being accepted, and a type naming an absent module failing as in production (spec edge case, research R2) (FR-007, FR-011, SC-003)
- [X] T026 [P] [US2] Add a case to `sbt-test…/TestModeWiringTest.java` with Actuator on the test class path and `management.endpoints.web.exposure.include=sagas`: the `sagas` endpoint bean exists and lists the instance a test started, and the `sagaforge` endpoint bean is absent (US2 scenario 3)

- [X] T044 [P] [US2] Add `sbt-test…/TestModeHandlerProxyTest.java` over `OrderTestApp` plus a `BeanPostProcessor` that wraps the command handler bean with Spring's `ProxyFactory` and a counting `MethodInterceptor` (research R7a, FR-019a). It covers:
  - a class (CGLIB) proxy: the advice runs exactly once per handling, for an immediate command and for an outbox command
  - an `@Transactional` handler method: it runs inside the transaction the unit of work opened (same transaction name)
  - an interface (JDK) proxy: the advice runs, or startup fails with a message naming the bean; record which in the class comment and in G-ADOPT-11 (T041)

**Checkpoint**: wiring mistakes surface in plain context tests.

---

## Phase 5: User Story 3 - Assert on saga state from a context test (Priority: P2)

**Goal**: the fixture's expectations work in a context test.

**Independent Test**: in the Spring example, `whenInvoking` with `instance(...)` expectations passes, and a wrong one fails with `SagaExpectationError` (quickstart §4).

- [X] T027 [US3] In `fx…/SagaFixture.java`, add `whenInvoking(Runnable action)`. It opens a recording (the reports sink of T004 plus the command, outcome and touched-instance capture that `publish` uses today), runs the action, closes the recording and returns `Then`. If the action throws, discard the recording and rethrow. Add `reset()`, which delegates to the infrastructure. In `fx…/LoopBackTransport.java`, record every give-up (command type, `CommandId`, classification, cause type, attempts) in a package-private record, saga-scoped or not, beside the existing saga-scoped `receiveFailure` report, and capture it in the recording. Add `Then.expectNoCommandSetAside()` and `Then.expectCommandSetAside(Class<?> commandType, FailureClassification classification)` (contracts/fixture-and-infrastructure.md, FR-017a, SF-20). Add the attached mode created by `InMemorySagaInfrastructure.fixture(runtime)`, in which `givenAggregates`, `aggregate` and record-and-answer throw `IllegalStateException("not available in a Spring context test: ...")` with the Spring alternative. Write Javadoc for each
- [X] T028 [P] [US3] Add `fx-test…/SagaFixtureWhenInvokingTest.java` (plain fixture, no Spring). It covers:
  - `whenInvoking(() -> commandGateway/eventPublisher calls)` recording the reports, commands and outcome events of the deliveries it caused
  - a throwing action propagating with nothing recorded
  - `reset()` making a repeated start association start again
  - a command sent outside a saga through the outbox whose handler throws a `FinalFailure`: `expectCommandSetAside(type, FINAL)` passes, `expectNoCommandSetAside()` fails naming the type, classification, cause type and attempts; the same for a saga-scoped command, whose saga also reacts as before (FR-017a)
- [X] T029 [US3] Add `sbt-test…/TestModeExpectationsTest.java` over `OrderTestApp`. It covers:
  - `sagas.whenInvoking(() -> service.place(...)).instance(Saga.class, id)` with `expectStatus`, `expectCompletedStep`, `expectCommands`, `expectOutcomeEvent`, `expectHistory` and `expectMetadata` passing
  - a wrong expectation throwing `SagaExpectationError` with the fixture's text
  - a missing instance failing with the saga type and association value
  - more than one instance failing the same way
  - `operations().list(...)` seeing the same instances
  - the attached-mode methods throwing as specified (FR-017 to FR-019)
  - a service that sends an outbox command outside a saga whose handler fails for good: `whenInvoking(...)` returns normally and `expectCommandSetAside(type, FINAL)` passes (FR-017a)
- [X] T030 [US3] Extend `ex-spring…/OrderApplicationContextTest.java` with quickstart §4: `whenInvoking` place `order-2`, then `instance(OrderProcessingSaga.class, "order-2")`, `expectStatus(COMPENSATED)`, `expectCompensations("compensatePayment")` (the compensation method's name; amended 2026-11-30) and `expectOutcomeEvent(SagaCompensated.class)`

**Checkpoint**: context tests read saga state through the fixture's vocabulary.

---

## Phase 6: User Story 4 - Drive time-based behaviour from a context test (Priority: P2)

**Goal**: deadlines, scheduled commands and retries move with the test's clock.

**Independent Test**: advancing time past a deadline runs the timeout step, with no real waiting (quickstart §5).

- [X] T031 [US4] (Satisfied by design, amended 2026-11-30: the attached fixture's `whenTimeElapses` drains the same loop-back transport, so no hook was added; `TestModeTimeTest` proves it.) Make `SagaFixture.whenTimeElapses`/`whenTimeReaches` in attached mode advance the infrastructure clock and call `SynchronousDelivery.deliverDue()` through a hook the attached fixture receives from `InMemorySagaInfrastructure.fixture(...)`, a `Runnable` for due delivery. A built fixture keeps calling the runtime directly. Update `fx…/InMemorySagaInfrastructure.java` and `fx…/SagaFixture.java`, and wire the hook in `sbt…/SagaForgeTestAutoConfiguration.java`
- [X] T032 [US4] Add `sbt-test…/app/DeadlineTestApp` (a saga with `@StartDeadline(name = "window", duration = "PT1H")`, a `@DeadlineExpired` timeout step and a step with `@RetryPolicy` whose handler fails transiently twice, plus a service that schedules a command in one hour). Add `sbt-test…/TestModeTimeTest.java`. It covers:
  - `whenTimeElapses(PT1H)` running the timeout step
  - `PT59M` leaving the deadline open (`expectOpenDeadline`)
  - the retrying step completing on attempt 3 (`expectAttempts`)
  - the scheduled command handled only at one hour
  - the recovery sweeper not running on a timer, while `operations().recover()` still works
  - each case taking under 1 s of real time (FR-014, FR-015, SC-004)

**Checkpoint**: time-based saga behaviour is testable in a context.

---

## Phase 7: User Story 5 - Keep tests independent while contexts are shared (Priority: P3)

**Goal**: the annotation switches the mode on, and state is reset before every test method.

**Independent Test**: a hand-driven `TestContextManager` over an annotated class shows the reset and the cache key (quickstart §6).

- [X] T033 [US5] Create `sbt…/AutoConfigureSagaForgeTest.java` (public annotation: `TYPE`, `RUNTIME`, `@Documented`, `@Inherited`, Javadoc showing `@SpringBootTest` use). Create `sbt…/SagaForgeTestContextCustomizerFactory.java`, a package-private `ContextCustomizerFactory` that uses `TestContextAnnotationUtils.hasAnnotation` and returns a customizer applying `SagaForgeTestMode.initializer()`, with `equals`/`hashCode` by class. Register it in `sbt-res/spring.factories` under `org.springframework.test.context.ContextCustomizerFactory`
- [X] T034 [US5] Create `sbt…/SagaStateResetTestExecutionListener.java`, a package-private `AbstractTestExecutionListener` with order `DependencyInjectionTestExecutionListener.ORDER + 1`. In `beforeTestMethod`, when the test's application context contains `SagaForgeTestMode.BEAN_NAME`, it calls `SagaForgeTestMode.fixture(context).reset()`. Register it in `sbt-res/spring.factories` under `org.springframework.test.context.TestExecutionListener`
- [X] T035 [US5] Add `sbt-test…/TestModeAnnotationTest.java`. It drives `new TestContextManager(AnnotatedSample.class)` by hand, where `AnnotatedSample` is annotated `@SpringBootTest(classes = OrderTestApp.class, webEnvironment = NONE)` and `@AutoConfigureSagaForgeTest`, calling `beforeTestClass`, `prepareTestInstance`, `beforeTestMethod` and `afterTestMethod` on two test methods. It covers:
  - the `SagaFixture` being injected
  - an instance started in method one being gone in method two
  - the clock back at its start and ids restarting at `saga-1`
  - a second annotated class with the same configuration sharing the cached context
  - an unannotated class getting a different context without the test mode

  Record in the class comment that this stands in for `SpringExtension` (G-008-04, G-020-06)
- [X] T036 [P] [US5] Add `sbt-test…/TestModeIsolationTest.java` (programmatic switch). It covers:
  - two contexts in one JVM not sharing instances
  - `sagas.reset()` mid-test letting a used association start again
  - the suite giving the same results when run twice with `-Dsurefire.runOrder=reversealphabetical` (document the command in the class comment; SC-005)

**Checkpoint**: all five stories are independently functional.

---

## Phase 8: Polish & Cross-Cutting Concerns

- [X] T037 [P] Add `sbt-test…/ProductionUnaffectedTest.java`. It covers:
  - with the module on the class path and no switch, a context without a `DataSource` failing with the starter's missing-storage description, never using in-memory storage
  - a `@Tag("container")` case where, with Postgres and no switch, the context assembles `PostgresStorageProvider`, `SchemaInitializer` and `InMemoryTransport` exactly as without the module
  - the starter's configuration metadata (`META-INF/spring-configuration-metadata.json` plus `additional-spring-configuration-metadata.json`) containing no property under `saga-forge.test` (SC-006, FR-004)
- [X] T038 [P] Add `saga-forge-spring-boot-test` (test scope) and `spring-data-keyvalue` (test scope) to `saga-forge-example-jmolecules/pom.xml`. Add `ex-jm…/OrderApplicationContextTest.java`, mirroring T024 for the jMolecules example. Use its own map-repositories configuration if its repository is a Spring Data repository, or else the example's existing in-memory repository, and record which one in the class comment. Cover the three scenarios (FR-022)
- [X] T039 [P] Write `saga-forge-spring-boot-test/README.md` (coordinates in test scope, the annotation, the programmatic switch, what is replaced, delivery and transactions, time, reset, conflicts, limits). Write `docs/guide/spring-context-tests.md` with snippets copied from compiling tests that name their source files. The `@SpringBootTest` snippet comes from the compiling `AnnotatedSample` of T035. Add the page to `mkdocs.yml` after `testing.md`. Link it from `docs/guide/testing.md` and add G-020-01, -02, -05, -07 and -08 in plain words to `docs/guide/limitations.md`. The page gives the module's coordinates at the release that ships it (the one after 0.5.0), not 0.5.0, and includes: the asynchronous-listener recipe (a `SyncTaskExecutor` named `applicationTaskExecutor`, or Modulith's `Scenario`) from T022; rollback-only after a failing immediate-send handler, from T021 (d); and `expectCommandSetAside` for commands sent outside a saga. Update `saga-forge-test/README.md` (`whenInvoking`, `reset`, `InMemorySagaInfrastructure` for integrations)
- [X] T040 [P] Update `docs/architecture.md` (module responsibilities: the Spring test module and its relation to the fixture), `docs/agents/saga-forge/SKILL.md` and `docs/agents/AGENTS-snippet.md` (how to write a Spring context test), then run `docs/guide/build-llms-full.sh` and commit the regenerated `llms-full.txt`
- [X] T041 Update `.specify/memory/memory.md`:
  - G-009-01 closed by 020
  - G-020-01 to G-020-08 confirmed or adjusted to what was built
  - G-ADOPT-13: the rollback-only trap confirmed by T043 and T021 (d) (or corrected if they disagree); G-ADOPT-11: advice on handler beans proven by T044, with the JDK-proxy outcome
  - DEC-020-01 left as it is

  Mark 020 done in `.specify/memory/roadmap.md`. In `AGENTS.md`, update Current Status (a 020 entry), the Module Map (`saga-forge-spring-boot-test`; `saga-forge-test` gains `InMemorySagaInfrastructure`) and Known Gaps (020 gaps)
- [X] T042 Run `mvn spotless:apply`, then `mvn -Pcontainer-tests verify` and `mvn -P release -Dgpg.skip -DskipTests install`. Record the test count in `AGENTS.md`'s Current Status. Walk quickstart.md §1–§8 and confirm each expected outcome (SC-007: confirm that no new storage, context-store or delivery double was added outside `saga-forge-test`; SC-008)

---

## Dependencies & Execution Order

- **Setup (T001–T003)** → **Foundational (T004–T019)** → stories.
- Inside Foundational:
  - T004 → T005 → T006 → T007 → T008
  - T009 → T010, independent of T004–T008 (different module)
  - T011 → T012; T013, T016 → T014; T016 → T015; T017; then T018 needs T006, T009 and T011–T017
  - T019 needs T018
- **US1 (T020–T024)** needs Foundational. T023 → T024.
- **T043** needs only the starter (T009 not required); it can run any time after Setup.
- **US2 (T025–T026, T044)** needs Foundational, independent of US1.
- **US3 (T027–T030)**: T027 needs T004 and T006. T021 (d) needs T013 only; the max-attempts case of T020 needs T018. T029 needs T018 and T027. T030 needs T024 and T027.
- **US4 (T031–T032)** needs T018 and T027 (attached mode).
- **US5 (T033–T036)** needs T018 and T027 (`reset`).
- **Polish (T037–T042)** after the stories. T041 and T042 last.

### Parallel opportunities

- T008 beside T009–T010 (fixture and starter are different modules).
- T013 beside T011–T012.
- After Foundational: T020, T021, T022 and T025 together (different test files). US2's T026 joins them.
- T028 beside T029 once T027 is done.
- Docs T039 and T040, and T037/T038, in parallel.

## Parallel Example: after Foundational

```text
US1: T020 TestModeDeliveryTest, T021 TestModeTransactionsTest, T022 TestModeModulithTest
US2: T025 TestModeMisconfigurationTest, T026 sagas endpoint case, T044 TestModeHandlerProxyTest
any time: T043 ImmediateSendRollbackContainerTest (starter, container)
then US1: T023 → T024 (Spring example)
```

## Parallel Example: Polish

```text
T037 ProductionUnaffectedTest
T038 jMolecules example context test
T039 README + guide page
T040 architecture, agents docs, llms-full.txt
```

## Implementation Strategy

### MVP (User Story 1)

Phases 1 and 2, then Phase 3. The result is a Spring Boot application whose sagas run end to end in a context test
with no database, container or broker, proven on the Spring example.

### Incremental delivery

1. MVP (US1).
2. US2: wiring mistakes caught in plain context tests.
3. US3: the fixture's expectations in context tests.
4. US4: time-based behaviour.
5. US5: the annotation path and per-test reset.
6. Docs, register and verification (T037–T042).
