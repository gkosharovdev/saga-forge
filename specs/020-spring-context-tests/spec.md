# Feature Specification: Spring Context Tests Without a Database

**Feature Branch**: `020-spring-context-tests`

**Created**: 2026-11-27

**Status**: Planned

**Input**: User description: "Roadmap item 020: Spring context tests without a database (SF-12, closes G-009-01, addresses G-009-02). See .specify/memory/roadmap.md "020" brief."

## Context

Postgres is the only storage Saga Forge ships. A Spring Boot application that uses the starter therefore cannot start
its application context in a test without a database: it either runs every context test against a database in a
container, or switches Saga Forge off and loses exactly what the test should cover. Wiring mistakes, such as a saga bean
the model cannot find, a handler with no bean, a missing aggregate resolver, a misnamed property or a listener that never
receives a saga's events, show up only in container suites, which are slow and often not run on every change.

The saga test fixture (009, `SagaFixture`) tests a saga's behaviour in milliseconds, but it is handed saga and handler
instances by the test. It never starts the application's context, so it cannot catch wiring mistakes. G-009-01 deferred
both a helper that builds on an application context's beans and a test slice that starts a context without a database
or transport.

Mature frameworks give applications this kind of test: Spring Boot's test slices and `@AutoConfigure…` annotations, Axon
Framework's in-memory event store and token store for integration tests, MassTransit's in-memory test harness. This
feature gives Saga Forge the same thing: a test switches on a test mode, and the application context starts with the
real starter, the real runtime and the application's own beans, while Saga Forge's storage, context store, message log
and delivery are replaced by the fixture's in-memory parts, and delivery is synchronous.

The need was reported by booking-service's migration attempt (feedback SF-12, W12). booking-service never adopted Saga
Forge, so W12 is a reported need, and no success criterion depends on an adopter.

## Decisions Taken In This Spec

These settle the roadmap brief's open questions. The first three were answered by the user on 2026-11-27; each is
reflected in the requirements below.

- **D1 — In-memory storage is test-scope only (user, 2026-11-27; Constitution Principle IV).** Saga Forge's in-memory
  storage, context store and message log are not a fourth storage kind. They ship only in a test artifact. They are
  never a `saga-forge.storage.type` value and never part of the starter's production detection. Only the test mode
  switches them on, and a context running with them says so (FR-016). Production storage stays Postgres, MySQL or
  MongoDB.
- **D2 — A new module, `saga-forge-spring-boot-test` (user, 2026-11-27).** It depends on the starter and on
  `saga-forge-test`, which keeps 009's posture of core and runtime only, with no Spring. This follows Spring Boot's own
  split between the auto-configuration and its test auto-configuration. Applications add it in test scope only.
- **D3 — Saga Forge supplies transactions, not the application's persistence (user, 2026-11-27).** When the
  application defines no transaction manager, the test mode supplies an in-memory one that Saga Forge's unit of work
  and the application's own transactional code share. When the application does define one (for example over an
  embedded database for its own tables), Saga Forge joins it as in production. The application's own repositories and
  tables are the application's: a test replaces them with test doubles of its own or brings its own database. Saga
  Forge's test mode never uses the application's data source.
- **D4 — Reuse the fixture's in-memory parts, no third copy.** The test mode is built from 009's in-memory transaction,
  storage, context-store and loop-back delivery parts, including the durable context-value check. It does not add a
  third set of in-memory doubles. G-009-02 (the runtime's test doubles beside the fixture's) is not removed, because the
  Maven cycle remains, but it does not grow.
- **D5 — Synchronous delivery by default.** Events and outbox commands are delivered on the calling thread once the
  transaction that produced them commits, until none is left. When the call that started a saga returns, the saga has
  reached its next resting point: waiting, at a deadline, or terminal. A test needs no polling, sleeps or timeouts. The
  relay, its leadership and its poll interval play no part.
- **D6 — The same wiring as production, minus storage and delivery.** Model collection, startup validation, the host
  SPIs (saga objects, handler instances, parameter resolvers, aggregate resolvers), vocabularies, event sources,
  application-event routes (008/014), outcome events, metadata, telemetry, operations and the Actuator endpoints run
  through the same starter auto-configuration as in production. Only storage, the context store, the message log and
  outbox, delivery, the clock and, under D3, the transaction manager are replaced. A misconfiguration fails the test
  context with the same failure text as production.
- **D7 — Time is the test's.** The test mode replaces the shared clock with the fixture's controllable clock. Deadlines
  and scheduled commands come due only when the test advances time. Retry waits advance the clock instead of sleeping,
  as in the fixture (009).
- **D8 — Expectations reuse the fixture's vocabulary.** A context test reads saga state through an injectable test
  view that offers the fixture's expectations (status, completed steps, commands, context values, outcome events, open
  deadlines, history, metadata), selected by saga type and association value. `SagaOperations` (015) also works as in
  production. Real handlers run. The fixture's record-and-answer mode does not apply inside a context: a test that wants
  a handler stubbed replaces that bean through Spring's own test support.
- **D9 — Two ways in.** Applications switch the test mode on with one annotation on a Spring Boot test class, following
  the `@AutoConfigure…` convention (proposed name `@AutoConfigureSagaForgeTest`). Contexts started without the Spring
  test framework (`SpringApplicationBuilder`, `ApplicationContextRunner`) use an equivalent programmatic switch. This
  repository's own tests rely on the second way, because they cannot use `@SpringBootTest` (G-008-04).
- **D10 — State is per context, reset per test.** In-memory saga state lives as long as its application context.
  Because the Spring test framework caches contexts across test classes, the test mode clears instances, context
  values, messages, recorded expectations and the clock before every test method. A test can also reset on demand.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - Run an application's sagas end to end in a context test with no database (Priority: P1)

An application developer writes a Spring Boot test that starts the whole application context with Saga Forge's test
mode switched on. No database, container or broker is involved. The test calls application code that publishes a
saga's start event, for example the Spring example's order placement, and when the call returns, the saga has run all
the steps it can, through the application's real command handlers, services and listeners.

**Why this priority**: this is the gap itself (SF-12, G-009-01). Without it, an application's saga wiring is tested
only in container suites.

**Independent Test**: in `saga-forge-example-spring`, a context test with no data source places three orders, one in
stock, one out of stock and one with a declined payment. It checks that they end `COMPLETED`, `COMPENSATED` with the
payment refunded, and `FAILED` with `FailedOrders` told once. These are the same outcomes `OrderApplicationContainerTest`
checks over Postgres.

**Acceptance Scenarios**:

1. **Given** the Spring example's context in test mode with no data source, **When** the test places an order in stock,
   **Then** on return the saga is `COMPLETED`, the payment provider holds the charge and the order is completed.
2. **Given** the same context, **When** the test places an order that is out of stock, **Then** on return the saga is
   `COMPENSATED` and the payment is refunded.
3. **Given** the same context, **When** the test places an order whose payment is declined, **Then** on return the
   saga is `FAILED` and the application's `SagaFailed` listener has received the outcome event exactly once.
4. **Given** application code publishes the start event through Spring's application event publisher inside its own
   transaction (014), **When** that transaction rolls back, **Then** no saga starts.

---

### User Story 2 - Catch wiring mistakes without containers (Priority: P1)

An application developer breaks the wiring, for example by removing the bean a command handler lives on, giving a saga
an invalid step or misspelling a Saga Forge property. A plain context test in test mode fails at startup with the same
explanation the application would show in production. The mistake no longer waits for a container suite.

**Why this priority**: catching wiring mistakes is what context tests add over fixture tests, so it ranks with Story 1.

**Independent Test**: the starter's misconfiguration cases that do not concern storage are each started in test mode.
Each fails with the same failure-analyzer description and action as in production.

**Acceptance Scenarios**:

1. **Given** a model with an invalid saga, **When** a context starts in test mode, **Then** startup fails with the same
   validation report as in production.
2. **Given** a command type whose handler host has no bean, **When** a context starts in test mode, **Then** startup
   fails with the same failure description as in production.
3. **Given** a valid application with Actuator, **When** a context starts in test mode, **Then** its startup log names
   the test in-memory storage, and the `sagas` endpoint lists the instances the test created. The `sagaforge` endpoint,
   which reports the relay and the message log, is absent (amended at plan time, research R11).

---

### User Story 3 - Assert on saga state from a context test (Priority: P2)

An application developer injects a test view into the context test and states what the saga must have done, using the
same expectations as fixture tests: its status, completed steps, sent commands, context values, outcome events, open
deadlines and history. The developer looks up the instance by saga type and association value, for example
`OrderProcessingSaga` with `orderId` `order-1`.

**Why this priority**: without it, a test must read storage or operations results by hand. It is valuable, but Story 1
can already assert through application state and `SagaOperations`.

**Independent Test**: a context test in the Spring example states, through the test view, that an order's saga is
`COMPENSATED`, that `processPayment` was compensated and that a `SagaCompensated` outcome event was produced. A wrong
expectation fails with the fixture's error type and message style.

**Acceptance Scenarios**:

1. **Given** a saga that completed, **When** the test asks the view for that instance by saga type and association
   value and expects `COMPLETED` with its completed steps, **Then** the expectations pass.
2. **Given** an expectation that does not hold, **When** it is checked, **Then** the test fails with a
   `SagaExpectationError` naming the instance, the expected value and the actual one.
3. **Given** no instance for the association value, **When** the test asks for it, **Then** the test fails and names
   the saga type and association value it looked for.
4. **Given** the same context, **When** the test lists instances through `SagaOperations`, **Then** it sees the same
   instances the view shows.

---

### User Story 4 - Drive time-based behaviour from a context test (Priority: P2)

An application with saga deadlines or step retries tests them in a context. The test advances the clock, and the
deadlines that came due are delivered on the test's thread before the call returns. A retried step's waits pass
without the test sleeping.

**Why this priority**: deadlines (017) and retries (005) are where wiring and time interact. Without control of the
clock, such a test would have to wait in real time.

**Independent Test**: a context test over a saga with a deadline starts the saga, advances time past the deadline, and
sees the timeout step run and the instance reach its timeout outcome. A second test advances time to just before the
deadline and sees the deadline still open.

**Acceptance Scenarios**:

1. **Given** a saga instance with an open deadline, **When** the test advances time past it, **Then** the
   `@DeadlineExpired` step has run when the call returns.
2. **Given** a step with a retry policy whose handler fails transiently twice, **When** the triggering event is
   delivered, **Then** the step completes on the third attempt and no real time passes beyond the test's own work.
3. **Given** a scheduled command due in one hour, **When** the test advances time by 59 minutes, **Then** the command
   has not been handled, and **When** it advances one more minute, **Then** it has.

---

### User Story 5 - Keep tests independent while contexts are shared (Priority: P3)

Several test classes share one cached application context. Each test method starts with no saga instances, no
messages and the clock at its start value, so the order in which tests run does not matter.

**Why this priority**: shared state makes tests flaky as soon as a suite grows. The default reset prevents that, but
a single test class works without it.

**Independent Test**: two test methods that place an order with the same id each start a new instance and do not see a
duplicate start.

**Acceptance Scenarios**:

1. **Given** a test that left an instance in `RUNNING` with an open deadline, **When** the next test method starts,
   **Then** there are no instances, no messages and no open deadlines, and the clock is back at its start value.
2. **Given** a test that resets on demand in the middle of a method, **When** it publishes a start event used before,
   **Then** a new instance starts.

---

### Edge Cases

- **Application defines its own transaction manager** (for example over an embedded database for its own tables): Saga
  Forge's unit of work joins it, its in-memory storage takes part in commit and rollback, and Saga Forge never creates
  its schema in, or reads from, the application's data source.
- **Application defines a data source, or Postgres storage is on the class path**: the test mode still uses in-memory
  storage. Postgres storage configuration, schema initialisation and the schema check back off, and the context does
  not fail on a missing schema.
- **`saga-forge.storage.type` is set in the application's configuration**: a value naming a present module is
  accepted, and the test mode's storage is used. A value naming an absent module fails as in production. The test mode
  never rewrites properties (amended at plan time, research R2).
- **`saga-forge.transport.modulith-interop` is on, or Spring Modulith is on the class path**: the test mode keeps its
  own in-memory message log. Recorded events still reach `@ApplicationModuleListener`s and Spring listeners inside the
  unit of work as in production (008/014). Modulith's publication registry is not used for Saga Forge's delivery.
- **The application replaces a Saga Forge bean** (its own outbox, storage provider, context store or event receiver
  decorator): an application storage or outbox bean conflicts with the test mode, and the context fails with a message
  that names the bean and says the test mode supplies it. Decorators that only wrap the event receiver keep working.
- **A context value the production storage would reject** (not durable): the test fails as the fixture does, with
  `UnsupportedContextValueException`, so a value that works only in memory is caught.
- **Delivery that never quiesces** (a saga that sends events to itself without end): synchronous delivery stops after a
  bounded number of deliveries per call and fails the call with a message naming the last message type.
- **An exception in application code after the saga's unit of work committed**, such as a listener that throws: it
  reaches the test the same way it reaches the caller in production, not swallowed by synchronous delivery.
- **Several threads call the application at once** in one test: Saga Forge's transactions are serialised across
  threads, so the in-memory rollback stays correct, and each caller returns once the work it produced has quiesced. A
  wait of more than 10 seconds fails with both threads named (amended at plan time, research R7, G-020-05).
- **The test mode module is on a production class path by mistake**: nothing switches it on without the test annotation
  or the programmatic switch. A production context never picks in-memory storage on its own.
- **A command handler fails inside the application's transaction**: a command sent outside a saga with immediate
  delivery runs in a unit of work that joins the caller's transaction. When its handler fails, the unit of work marks
  that transaction rollback-only, as in production, so the caller's commit fails with Spring's
  `UnexpectedRollbackException` even if the caller caught the handler's exception. The test mode reproduces this with
  its in-memory transaction manager and with the application's own (amended 2026-11-30, G-ADOPT-13).
- **An outbox command fails for good with no saga to tell**: the relay sets it aside, and in production nobody is told
  (G-ADOPT-13). A context test sees it: the test view records every outbox command given up, saga-scoped or not, and
  offers an expectation on it, so a lost command cannot leave a test green (amended 2026-11-30, SF-20).
- **An application listener runs asynchronously** (`@Async`, or Spring Modulith's `@ApplicationModuleListener`, which
  is `@Async` after commit): it runs on another thread, so the call that published the event can return before the
  listener and the saga work it causes have run. Synchronous delivery covers the calling thread only. The guide shows
  the two remedies: a synchronous task executor in the test context, or awaiting the listener (Modulith's `Scenario`)
  (amended 2026-11-30, G-020-08).
- **A command handler bean is proxied** (Spring AOP advice, `@Transactional`, or a resilience library's annotations):
  Saga Forge invokes the bean the context holds, so the advice runs around every handling, as in production (amended
  2026-11-30, G-ADOPT-11).
- **Recovery sweeps and the abandoned-start report**: they do not run on a timer in test mode. A test can run a
  recovery through `SagaOperations.recover()` explicitly.

## Requirements *(mandatory)*

### Functional Requirements

**Activation and scope**

- **FR-001**: A new test artifact, `saga-forge-spring-boot-test`, MUST provide Saga Forge's Spring test mode. It depends
  on the starter and `saga-forge-test`, and `saga-forge-test` MUST keep depending on core and runtime only (D2).
- **FR-002**: A test MUST be able to switch the test mode on with one annotation on a Spring Boot test class (D9).
- **FR-003**: A context started without the Spring test framework MUST be able to switch the test mode on with an
  equivalent programmatic switch that produces the same beans and behaviour (D9).
- **FR-004**: In-memory storage MUST be reachable only through the test mode. It MUST NOT be a `saga-forge.storage.type`
  value, MUST NOT be chosen by the starter's storage detection, and MUST NOT appear in the starter's configuration
  metadata (D1).

**What is replaced, what stays**

- **FR-005**: In test mode, Saga Forge's storage provider, context store, message log and outbox, and event delivery
  MUST be the fixture's in-memory parts (D4). Postgres storage configuration, schema initialisation, schema checks,
  the relay and its leadership MUST back off.
- **FR-006**: Everything else MUST be wired by the same starter auto-configuration as in production: model collection
  and startup validation, saga object and handler instance providers, parameter and aggregate resolvers, vocabularies,
  event sources, the inbound and outbound application-event routes, outcome events, metadata accessors, telemetry,
  operations and the Actuator endpoints (D6).
- **FR-007**: A misconfiguration unrelated to storage MUST fail a test-mode context with the same failure description
  and action as in production (D6).
- **FR-008**: When the application defines no transaction manager, the test mode MUST supply an in-memory one, which
  the application's transactional code and Saga Forge's unit of work share. A rollback MUST discard Saga Forge's
  writes and messages of that transaction (D3). A unit of work that joined the application's transaction and failed
  MUST mark that transaction rollback-only, and its commit MUST then fail with `UnexpectedRollbackException`, exactly as
  under a production transaction manager (amended 2026-11-30, G-ADOPT-13).
- **FR-009**: When the application defines a transaction manager, Saga Forge's unit of work MUST join it as in
  production. The test mode MUST NOT use or initialise any application data source (D3).
- **FR-010**: The test mode MUST apply the same durable context-value rule as production storage and fail with
  `UnsupportedContextValueException` on a value production storage would reject (D4, 009 FR-019).
- **FR-011**: An application bean that replaces Saga Forge's storage provider, context store, message store or outbox
  MUST make a test-mode context fail with a message naming the bean (edge cases).

**Delivery and time**

- **FR-012**: In test mode, events and outbox commands MUST be delivered on the calling thread after the transaction
  that produced them commits, until none is left that is due, before the call returns (D5). Instance locking,
  duplicate detection, retries, compensation and outbox command failure feedback MUST behave as in production. A
  failing outbox command MUST be attempted up to `saga-forge.transport.max-attempts` (the relay's default when unset)
  before it is given up, unless its failure is final, as the relay does. Retries happen without the relay's backoff
  (G-012-05) (amended 2026-11-30).
- **FR-013**: Synchronous delivery MUST stop after a bounded number of deliveries triggered by one call and fail that
  call with a message naming the last message type delivered. The default bound MUST be at least 1,000, and a test
  MUST be able to change it.
- **FR-014**: The test mode MUST replace the shared clock with a controllable clock. A test MUST be able to advance
  time or set it to an instant, and deadlines and scheduled commands that came due MUST be delivered before that call
  returns. Retry waits MUST advance the clock instead of blocking (D7).
- **FR-015**: Recovery sweeps MUST NOT run on a timer in test mode. `SagaOperations.recover()` MUST remain callable.

**Visibility and assertions**

- **FR-016**: A test-mode context MUST say in its startup log that it runs on test in-memory storage with synchronous
  delivery (D1). The `sagaforge` endpoint is absent in test mode (amended at plan time, research R11).
- **FR-017**: The test mode MUST provide an injectable test view that finds instances by saga type and association
  value and offers the fixture's expectations on them: status, completed and compensated steps, sent commands, context
  values, outcome events, open deadlines, history, resolution and metadata (D8).
- **FR-017a**: The test view MUST record every outbox command the delivery gave up, whether a saga sent it or not, with
  its command type, classification (`FINAL` or `EXHAUSTED`), cause type and attempts, and MUST offer an expectation
  that none was given up and one that a given command type was. Production sets such a command aside, and for a
  command sent outside a saga nobody is told (G-ADOPT-13), so this is the only place a test sees it (amended
  2026-11-30, SF-20).
- **FR-018**: A failed expectation MUST throw the fixture's `SagaExpectationError` with the fixture's message style. A
  lookup that finds no instance, or more than one, MUST fail and name the saga type and association value.
- **FR-019**: `SagaOperations` MUST work in test mode as in production and see the same instances as the test view.
- **FR-019a**: A command handler hosted on a proxied bean MUST run with its advice, both for immediate and for outbox
  delivery, in test mode and in production (amended 2026-11-30, G-ADOPT-11).

**Isolation**

- **FR-020**: With the annotation, the test mode MUST clear saga instances, context values, messages, open deadlines,
  recorded expectations and the clock before every test method (D10). A test MUST also be able to reset on demand.
  State MUST NOT be shared between two application contexts.

**Repository deliverables**

- **FR-021**: `saga-forge-example-spring` MUST ship a context test with no data source that covers the three scenarios
  of `OrderApplicationContainerTest` (Story 1) and runs in the default build, without the container profile.
- **FR-022**: `saga-forge-example-jmolecules` MUST ship an equivalent context test, to keep the examples in step.
- **FR-023**: The module's README, a user-guide page, `docs/agents/saga-forge/SKILL.md`, `docs/agents/AGENTS-snippet.md`
  and `llms-full.txt` MUST document the test mode, with snippets copied from compiling tests. The guide's limitations
  page MUST list the gaps this feature records.
- **FR-024**: The new module MUST be published to Maven Central with the other modules and documented for test scope.

### Key Entities

- **Test mode**: a switch on a Spring application context (annotation or programmatic) that replaces Saga Forge's
  storage, message log, delivery, clock and, when absent, transaction manager with in-memory parts. It lives as long as
  its context.
- **Test view**: the injectable entry point for expectations in a context test. It looks up instances by saga type and
  association value and returns the fixture's expectation vocabulary for them. It also advances the clock and resets
  state.
- **Test in-memory storage**: the fixture's storage provider, context store and message log, which hold all Saga Forge
  state for one context, enforce the durable value rule and take part in the shared transaction.
- **Synchronous delivery**: the fixture's loop-back delivery. It hands every committed, due message to the runtime on the
  calling thread until none is left, within a bound per call.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: The Spring example's context test runs the three order scenarios with no database, container or running
  broker. The outcomes, statuses and handler effects are the same as the container test's.
- **SC-002**: That test needs no polling, sleep or timeout. Its three scenarios run in under 2 seconds after the context
  has started, and the context starts in under 10 seconds on a developer machine.
- **SC-003**: Every starter misconfiguration case not about storage fails in test mode with a description identical to
  production's.
- **SC-004**: A deadline one hour away is tested by advancing time, and the test takes no more than 1 second of real
  time for it.
- **SC-005**: Test methods that share a context give the same results in any order, shown by a suite run twice in
  different orders.
- **SC-006**: No production context starts on in-memory storage. Every production detection path is tested to show
  that it never selects it.
- **SC-007**: No new in-memory storage, context store or delivery double is added to the repository: the test mode
  reuses the fixture's.
- **SC-008**: The whole build passes, container suites included, and so does the release build with Javadoc.

## Assumptions

- Applications use Spring Boot 4.1 with the starter (008). Their own test suites use Spring Boot's test support on the
  JUnit version it requires. This repository keeps its own JUnit line (G-008-04), so its own acceptance tests use the
  programmatic switch.
- The fixture's in-memory parts (009) can be made reachable from the new module without making them public API of
  `saga-forge-test`. How that is done is a plan decision.
- An application that needs its own tables in a context test brings its own embedded database, or test doubles for its
  repositories. The Spring example uses an in-memory `OrderRepository` in its context test and excludes Spring's own
  JDBC auto-configuration there.
- Spring Modulith's `Scenario` support (G-008-01) remains out of scope. The test mode must not prevent an application
  from using `Scenario` for its own listeners.
- Out of scope: in-memory storage usable in production, a Quarkus test mode (G-007-01), record-and-answer of handlers
  inside a context (D8), and asynchronous relay testing in memory. Applications that want the relay's real timing keep
  container suites.

## Gaps To Record

Recorded in `.specify/memory/memory.md`, "Spring context tests (020)", at plan time: G-020-01 to G-020-07. Added
2026-11-30: G-020-08 (asynchronous application listeners run outside synchronous delivery).

## Amendments 2026-11-30

Taken from booking-service's 0.5.0 assessment and its follow-up comments (SF-19, SF-20) before implementation started,
so that the test mode behaves like production where that adopter will rely on it:
- rollback-only semantics of a failing unit of work in a joined transaction (FR-008, edge case; G-ADOPT-13)
- outbox command attempts from `saga-forge.transport.max-attempts` (FR-012)
- outbox commands given up are visible to the test (FR-017a; SF-20)
- asynchronous listeners documented and tested (edge case; G-020-08)
- advice on proxied handler beans runs (FR-019a; G-ADOPT-11)
