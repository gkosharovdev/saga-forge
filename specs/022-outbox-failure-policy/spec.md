# Feature Specification: Failure Policy for Outbox Commands

**Feature Branch**: `022-outbox-failure-policy`

**Created**: 2026-12-05

**Status**: Draft

**Input**: User description: "022 Failure policy for outbox commands (roadmap `.specify/memory/roadmap.md` "### 022";
closes G-ADOPT-08, G-ADOPT-10, G-ADOPT-11, G-ADOPT-12, G-ADOPT-13, G-020-10; probes G-ADOPT-17). Outbox command
failures are classified only through the marker interfaces `TransientFailure`/`FinalFailure`, which a jMolecules-only
domain cannot implement, so an unmarked business rejection is retried for minutes before the sender compensates.
Scope: a core `FailureClassifier` SPI consulted before the marker walk and composed like `DomainTypes`, with a starter
property listing exception types as final or transient and collecting `FailureClassifier` beans; one classification
shared by the relay and a step's `@RetryPolicy`; a per-command retry budget for outbox commands; a starter Resilience4j
adapter plus a guide recipe "Resilience4j inside a command handler" and a container test of
`LazyConnectionDataSourceProxy`; a test that Resilience4j advice runs on a `@CommandHandler` bean, covering CGLIB vs
JDK interface proxies; `CommandFailure`, `CompensationTrigger` and `OutcomeTrigger` gain the cause chain's types; a
non-saga outbox command that fails for good is reported to the application as a framework event; the starter's outbox
post-processor keeps a bean's other roles. Out of scope: failure categories with business meaning; durable step retry
backoff (G-005-01/-02)." (full text in the `/speckit-specify` request of 2026-12-05)

## Context

Saga Forge decides whether a failure is worth retrying in two places, and both decide only by marker interfaces:

- **A saga step** (005): a failure is retried when it, or a cause in its chain, implements `TransientFailure` or is an
  instance of a type in the step's `@RetryPolicy(retryOn = ...)`; it is final when it implements `FinalFailure`;
  anything else is `UNCLASSIFIED` and is not retried (the saga ends `FAILED`, with no compensation).
- **The relay** for an outbox command (007, 012): a failure that implements `FinalFailure` is given up on at once;
  anything else, unmarked failures included, is retried with the transport's global backoff up to
  `saga-forge.transport.max-attempts`, and then reported `EXHAUSTED` to the sending saga, which compensates.

`FailureClassification.of(Throwable)` is the shared marker walk. Four problems follow from it (checked on master,
2026-12-05):

1. **A pure domain cannot say "final"** (G-ADOPT-08). A domain marked only with jMolecules (016) has no Saga Forge
   types, so its business rejections are unmarked: the relay retries them for minutes (about 4 to 5 with the defaults)
   before the sender compensates. Adopters wrap every domain rejection in an application exception that implements
   `FinalFailure`.
2. **One retry budget for every outbox command** (G-ADOPT-10). The relay's attempts and backoff are transport-wide: sized
   for a remote payment provider they are far too long for a local aggregate command, and the reverse.
3. **The failure report names only the outermost type** (G-ADOPT-12). `CommandFailure.causeType`,
   `CompensationTrigger` and `OutcomeTrigger` carry one class name. A wrapper (the interim of problem 1, or a proxy's
   `UndeclaredThrowableException`) hides the domain type, so a compensation cannot react to it.
4. **A non-saga outbox command that fails for good is reported to no one** (G-ADOPT-13). The relay reports only
   saga-scoped commands; a policy's command is set aside silently, visible only to operators and a counter.

Two adjacent findings ride along because they concern the same handlers:

- **Resilience4j** (G-ADOPT-11). Applications that wrap outside calls in Resilience4j meet multiplied retries, two
  sources of retryability, and an untested question: does the advice run on a handler bean the runtime invokes? 020
  answered the generic part (`TestModeHandlerProxyTest`): a CGLIB-proxied handler bean runs its advice once per
  handling; a JDK interface proxy is accepted at startup and fails at its first handling with
  `BeanNotOfRequiredTypeException`, because handler beans are looked up by class.
- **The starter's outbox post-processor** (G-020-10) wraps every `Outbox` bean into an `ApplicationEventPublishingOutbox`.
  A bean that is both `Outbox` and `EventDispatcher` loses its dispatcher type, and startup fails with "No Saga Forge
  transport was assembled".
- **An outbox handler's transaction during a remote call** (G-ADOPT-17, probed only): the handler runs in a unit of work
  whose transaction also marks the message consumed, so a remote call holds a pooled connection idle in transaction. A
  container test settles whether a lazily connecting `DataSource` keeps the connection out of the call until the first
  statement; the recipe reports the result either way.

## Decisions Taken In This Spec

These settle the roadmap's spec questions; each is reflected in the requirements below. They are defaults the user may
overturn in `/speckit-clarify`.

- **D1: One classification, three sources, fixed precedence.** A failure is classified by, in order: (1) the configured
  failure classifiers, in their composition order, the first one that has a verdict wins; (2) the marker interfaces;
  (3) the sender's own list of retryable types (a step's `retryOn`, a command's `retryOn`, D4). When none has a verdict
  the failure is `UNCLASSIFIED`. Classifiers come first because they are how a domain that cannot carry markers is
  classified, and because configuration is where an application states a policy about types it does not own.
- **D2: A classifier sees the whole cause chain.** A classifier is asked about the failure as thrown and can match any
  element of its cause chain. The shipped type-list classifier matches the outermost element that is an instance of a
  listed type, so a domain rejection wrapped by a proxy or an application exception is still found. A classifier
  verdict is `FINAL`, `TRANSIENT` or "no verdict"; it never returns `EXHAUSTED` (exhaustion is counted).
- **D3: Steps and the relay share the classification, not the default.** The same composed classification decides for a
  saga step and for the relay. What happens to an `UNCLASSIFIED` failure stays as today: a step does not retry it (the
  saga ends `FAILED`), the relay retries it within the command's budget. Changing either default is a behaviour change
  this feature does not make.
- **D4: A command type may declare its own retry budget.** An outbox command type can declare attempts, backoff and
  retryable types with the framework-owned `@RetryPolicy`, never an alias of a third-party annotation. An undeclared
  command uses the transport's global settings. A per-type configuration property overrides the declaration, so
  operators can retune a budget without a rebuild. A budget on a command type that is not outbox-delivered is rejected
  by the scanner. A command's budget is durable backoff (the relay's due times), so the in-process limit on a step's
  total retry wait does not apply to it.
- **D5: Record the chain and the decider.** A command failure, a compensation trigger and an outcome trigger keep
  `causeType` (outermost, unchanged) and gain the cause chain's types, outermost first, bounded and cycle-safe, plus the
  type that decided the classification when a classifier or marker decided it. Never a message or a stack trace (as 012
  decided).
- **D6: A non-saga command's final failure is a framework event.** When the relay gives up on an outbox command that is
  not saga-scoped (`FINAL` or `EXHAUSTED`), it stores a `CommandFailed` event in the same transaction as the set-aside,
  delivered through the outbox like 011's outcome events and handed to no saga. It carries the command's identity
  (keyed or not, 021), its type, the classification, the cause types, the decider and the attempts; no payload, no
  failure message, no metadata (as outcome events, 019 D6). Its event id is derived from the command's identity, so a
  repeated report is one event. On by default, switchable like outcome events. A saga-scoped command keeps 012's report
  to its saga and produces no `CommandFailed`.
- **D7: A JDK interface proxy of a handler bean is rejected at startup.** Rather than invoking handlers through
  interfaces (a second lookup path for a case Boot's default class proxies already avoid), startup refuses a handler bean
  whose bean instance is not of its handler class, with a message naming the bean and the fix (class-based proxies).
- **D8: Resilience4j stays an adapter.** When Resilience4j is on the class path, the starter registers a classifier
  that makes an open circuit breaker and a full bulkhead transient. Its `ignoreExceptions` are not mapped to final: they
  mean "do not retry or count", not "business rejection". The adapter can be switched off.
- **D9: The outbox post-processor keeps a bean's dispatcher role.** Wrapping an `Outbox` bean keeps it the
  `EventDispatcher` it was, so a single bean serving both roles works; a bean that combines `Outbox` with any other
  Saga Forge role is refused at startup with the two-bean rule (narrowed in plan research R10).

## User Scenarios & Testing *(mandatory)*

### User Story 1 - A domain rejection compensates at once, with no Saga Forge type in the domain (Priority: P1)

A saga sends an outbox command whose handler is a jMolecules-only aggregate. The aggregate rejects the command with its
own domain exception. The application lists that exception type as final in configuration.

**Why this priority**: it removes the wrapper exceptions adopters write around every domain rejection, and the minutes
of pointless retries before a compensation; it is the problem this feature exists for.

**Independent Test**: configure a domain exception type as final, make the handler throw it (unwrapped and wrapped in
an unrelated exception), and check that the sender compensates after one attempt with the domain type reported.

**Acceptance Scenarios**:

1. **Given** `InsufficientCredit` listed as final in configuration and a handler that throws it, **When** the relay
   delivers the command, **Then** it is not retried, the sending saga compensates after the first attempt, and the
   compensation trigger's cause types include `InsufficientCredit` as the deciding type.
2. **Given** the same configuration and a handler whose proxy wraps `InsufficientCredit` in another exception, **When**
   the command fails, **Then** the outcome is the same, and the outermost `causeType` names the wrapper while the
   deciding type names `InsufficientCredit`.
3. **Given** an application `FailureClassifier` bean that calls `RateLimited` transient, **When** a saga step's handler
   throws `RateLimited` and the step's `@RetryPolicy` allows 3 attempts, **Then** the step is retried, as if
   `RateLimited` implemented `TransientFailure`.
4. **Given** a classifier that calls an exception transient while the exception implements `FinalFailure`, **When** it
   is thrown, **Then** it is treated as transient (D1) and the startup report or the guide says that classifiers win.

---

### User Story 2 - Each command retries as long as it deserves (Priority: P1)

A remote payment command should retry for minutes; a local aggregate command should give up after one or two attempts.

**Why this priority**: with a single budget, one of the two is always wrong; adopters compensate for it by classifying
every failure by hand.

**Independent Test**: declare a long budget on one outbox command type and none on another; make both handlers fail
transiently; check with the test clock that each is retried by its own budget.

**Acceptance Scenarios**:

1. **Given** `ChargeCard` declaring 8 attempts with growing backoff and `ReserveSeat` declaring none, **When** both
   handlers keep failing transiently, **Then** `ChargeCard` is attempted 8 times on its own schedule and `ReserveSeat`
   by the transport's global settings.
2. **Given** a per-type property for `ChargeCard` setting 3 attempts, **When** it keeps failing, **Then** it is attempted
   3 times (property over declaration, D4).
3. **Given** `@RetryPolicy` on a command type delivered in the unit of work (not outbox), **When** the model is
   validated, **Then** startup fails naming the type and the rule.
4. **Given** a command's `retryOn` listing `SocketTimeoutException`, **When** its handler throws it unmarked and no
   classifier has a verdict, **Then** it is retried within the command's budget; anything the classifiers call final is
   not (D1).

---

### User Story 3 - A policy learns that its command failed for good (Priority: P1)

A policy (an at-least-once listener outside any saga) sends a keyed outbox command. The handler rejects it finally, or
it exhausts its budget. The policy's module wants to react: record the rejection, notify someone, or start compensating
work of its own.

**Why this priority**: today such a failure is silent outside operations tooling, and the workaround (an immediate send
whose rejection rolls the listener's transaction back) has a trap.

**Independent Test**: send a keyed outbox command from outside a saga, make its handler fail finally, and check that one
`CommandFailed` event reaches an application listener with the identity the sender can recompute from type and key.

**Acceptance Scenarios**:

1. **Given** a policy that sends `OpenInquiry` keyed `request-42`, **When** its handler throws a final failure, **Then**
   the message is set aside and exactly one `CommandFailed` event is delivered to the application, carrying the
   command type, `FINAL`, the cause types, the deciding type, 1 attempt and the identity equal to the keyed identity of
   `OpenInquiry` and `request-42`.
2. **Given** the same command failing transiently until its budget is spent, **Then** one `CommandFailed` with
   `EXHAUSTED` and the attempt count is delivered.
3. **Given** a saga-scoped outbox command that fails for good, **Then** the saga is told as in 012 and no `CommandFailed`
   is produced (D6).
4. **Given** `CommandFailed` events switched off, **Then** the message is set aside as today and nothing is published.
5. **Given** the relay's report transaction is retried after a crash, **Then** the application still sees one
   `CommandFailed` for that command.

---

### User Story 4 - Resilience4j and outbox handlers work together, as documented (Priority: P2)

A developer protects an outside call inside a command handler with a Resilience4j circuit breaker, bulkhead and time
limiter, and wants to know how that combines with Saga Forge's retries and transactions.

**Why this priority**: the combination is common and its pitfalls (multiplied retries, sleeping in a transaction,
advice that may not run) are invisible until production.

**Independent Test**: in a Spring application with Resilience4j, open a breaker around a handler's call and check that
the relay backs off and retries instead of the saga compensating; check that the advice ran once per handling.

**Acceptance Scenarios**:

1. **Given** a handler bean with a circuit breaker that is open, **When** the relay delivers the command, **Then** the
   failure is transient, the relay backs off and retries, and the saga does not compensate while the budget lasts.
2. **Given** a full bulkhead, **Then** the same.
3. **Given** a breaker whose `ignoreExceptions` lists a type, **When** the handler throws it, **Then** Saga Forge's
   classification of that type is unchanged by the adapter (D8).
4. **Given** a class-proxied handler bean with Resilience4j advice, **When** the runtime handles a command, **Then** the
   advice runs once per handling.
5. **Given** a handler bean proxied through a JDK interface proxy, **When** the application starts, **Then** startup
   fails naming the bean and telling the developer to use class-based proxies (D7).
6. **Given** the guide, **Then** a recipe "Resilience4j inside a command handler" states: use timeouts, breakers and
   bulkheads around the outside call; avoid long Resilience4j retries in handlers; total calls are Resilience4j
   attempts times relay (or step) attempts; what a step's `@RetryPolicy` does that Resilience4j cannot (roll back and
   re-run the whole unit of work); and what the handler's transaction holds during a remote call, with the measured
   effect of a lazily connecting `DataSource`.

---

### User Story 5 - The same behaviour in tests (Priority: P2)

A developer tests classification, budgets and `CommandFailed` with the saga test fixture and the Spring context test
mode (020), with no database.

**Why this priority**: adopters test policies and sagas without containers; the policy has to hold where they test it.

**Independent Test**: in a fixture test, register a classifier and make a handler throw a listed type; expect the
compensation; send a non-saga outbox command that fails and expect a `CommandFailed`.

**Acceptance Scenarios**:

1. **Given** a fixture with a failure classifier, **When** a handler throws a type the classifier calls final, **Then**
   the saga compensates as in production.
2. **Given** a fixture whose outbox commands may be attempted several times, **When** a command with its own budget
   fails transiently, **Then** it is attempted by its own budget.
3. **Given** a fixture or a Spring context test, **When** a non-saga outbox command fails for good, **Then** an
   expectation for one `CommandFailed` (by command type, and optionally classification and identity) passes, beside
   the existing set-aside expectation.
4. **Given** the Spring context test mode, **When** the application declares `FailureClassifier` beans and the
   type-list property, **Then** they classify exactly as in the production context.

---

### User Story 6 - One bean can be both outbox and dispatcher (Priority: P3)

An application or test registers a single bean that is both the `Outbox` and the `EventDispatcher`.

**Why this priority**: a small trap found in 020; it only bites hand-assembled transports.

**Independent Test**: register one bean implementing both roles in a Spring context and check the runtime starts and
delivers.

**Acceptance Scenarios**:

1. **Given** one bean implementing `Outbox` and `EventDispatcher`, **When** the starter wraps the outbox to publish
   application events, **Then** the wrapped bean still dispatches events and the runtime starts.

---

### Edge Cases

- A classifier throws while classifying: the failure is treated as if that classifier had no verdict, the next source
  decides, and a diagnostic names the classifier. A classifier never turns a handled command into a crash of the relay.
- Two classifiers disagree: the first in composition order wins (D1); the starter orders beans by the usual ordering
  annotations, with the type-list property first.
- A type listed both final and transient in configuration: startup fails naming the type.
- A listed type that is not a `Throwable`, or does not exist on the class path: startup fails naming the property entry.
- A type list entry naming an `Error` type: rejected at startup, as `retryOn` rejects `Error` types today.
- An `Error` thrown by a handler stays `UNCLASSIFIED`; classifiers are not asked (as the marker walk does today).
- A cause chain with a cycle or deeper than the bound: the recorded cause types stop at the first repeat or the bound,
  and say they were truncated.
- A command budget of 1 attempt: the first transient failure exhausts it.
- A command's per-type property names a type that is not an outbox command in the model: startup fails naming it.
- A changed budget for messages already in the store: their next attempt uses the budget in force at that attempt.
- A non-saga outbox command whose payload cannot be read: set aside as today, and a `CommandFailed` is produced
  (`FINAL`, command type from the stored identity, an unreadable-payload cause; plan research R7).
- Modulith interop (outbox commands in Spring Modulith's registry): classification, budgets and `CommandFailed` hold
  there unchanged (plan research R13).
- An outcome event or a `CommandFailed` event is itself never the subject of a `CommandFailed`.
- Upgraded databases: compensation triggers stored before this feature have no cause chain; they read back with only
  `causeType`.

## Requirements *(mandatory)*

### Functional Requirements

**Classification**

- **FR-001**: Core MUST offer a failure classifier contract: given a failure, answer `FINAL`, `TRANSIENT` or no verdict,
  and, with a verdict, the type in the cause chain that decided it.
- **FR-002**: Core MUST offer a composition of classifiers, asked in order, the first verdict winning, followed by the
  marker interfaces and then the sender's retryable types (D1); with no classifier configured, every result MUST equal
  today's marker-based result.
- **FR-003**: The runtime (saga steps, start-compensation decisions, compensations' commands) and the in-memory
  transport's relay MUST classify through the same composition (D3); their handling of `UNCLASSIFIED` stays as today.
- **FR-004**: Core MUST ship a type-list classifier: given types named final and types named transient, it matches the
  outermost element of the cause chain that is an instance of a listed type (D2).
- **FR-005**: A classifier that throws MUST be treated as having no verdict, with a diagnostic naming it; an `Error`
  MUST stay `UNCLASSIFIED` without asking classifiers.
- **FR-006**: The runtime builder, the in-memory transport builder and the saga test fixture builder MUST accept
  classifiers.

**Per-command retry budget**

- **FR-007**: An outbox command type MUST be able to declare its retry budget (attempts, initial backoff, multiplier,
  maximum backoff, retryable types) with the framework-owned `@RetryPolicy` (D4).
- **FR-008**: The scanner MUST reject a retry budget on a command type that is not outbox-delivered, and validate the
  values as rule R19 does for steps; the new rule is numbered R34 in the design.
- **FR-009**: The relay MUST attempt a command by its declared budget, by a per-type configuration override when one is
  set, else by the transport's global settings; a command's budget MUST NOT be limited by the in-process total retry
  wait for steps.
- **FR-010**: A command's retryable types MUST count only after classifiers and markers (D1).

**Failure reports**

- **FR-011**: `CommandFailure`, `CompensationTrigger` and `OutcomeTrigger` MUST keep `causeType` and gain the cause
  chain's types, outermost first, bounded and cycle-safe, and the deciding type when there is one (D5); no message or
  stack trace.
- **FR-012**: Existing constructors MUST keep working (new fields empty), and stored failures and compensation
  triggers without the new fields MUST read back; the schema change this needs (a saga failure is stored in columns,
  so the chain needs one: plan research R6, V7) MUST follow the migration rules.

**Reporting a non-saga command's final failure**

- **FR-013**: When the relay gives up on an outbox command that is not saga-scoped, it MUST store one `CommandFailed`
  event in the same transaction as the set-aside, carrying the command identity (and whether it was keyed), command
  type, classification, cause types, deciding type and attempts (D6).
- **FR-014**: `CommandFailed` MUST be delivered through the outbox like outcome events, reach application listeners
  (in the starter, also as a Spring application event), be handed to no saga, and have an event id derived from the
  command identity so that a repeated report gives one event.
- **FR-015**: `CommandFailed` events MUST be switchable off (runtime/transport builders, a starter property, the fixture
  builder), on by default.
- **FR-016**: A saga-scoped command's final failure MUST keep 012's behaviour and produce no `CommandFailed`.

**Resilience4j and handler proxies**

- **FR-017**: The starter MUST register, when Resilience4j is on the class path and unless switched off by a property, a
  classifier that calls an open circuit breaker's and a full bulkhead's rejections transient; it MUST NOT map
  `ignoreExceptions` to final (D8). Resilience4j MUST stay out of core, the runtime and the transport (Principle I).
- **FR-018**: The starter MUST collect `FailureClassifier` beans and a type-list property (final and transient types),
  in a stated order (property first, then beans by their order), and pass them to the runtime and the transport.
- **FR-019**: A test MUST show that Resilience4j advice on a class-proxied `@CommandHandler` bean runs once per handling
  when the runtime handles a command.
- **FR-020**: Startup MUST refuse a handler bean whose instance is not of its handler class (for example a JDK interface
  proxy), naming the bean and the fix (D7).
- **FR-021**: A container test MUST establish whether a lazily connecting `DataSource` keeps a service handler's
  connection free during an outside call made before its first statement; the result goes into the recipe and
  G-ADOPT-17.

**Starter outbox wrapping**

- **FR-022**: The starter's outbox wrapping MUST keep the wrapped bean's `EventDispatcher` role, so one bean that is
  both `Outbox` and `EventDispatcher` still assembles a transport, and MUST refuse at startup, naming the two-bean
  rule, a bean that combines `Outbox` with another Saga Forge role (D9).

**Tests, observability and documentation**

- **FR-023**: The saga test fixture and the Spring context test mode MUST classify, apply budgets and produce
  `CommandFailed` as production does, and MUST offer an expectation for a `CommandFailed` event.
- **FR-024**: Diagnostics and telemetry for a command failure MUST say which source decided the classification
  (classifier, marker, retryable types, default) and the deciding type; the existing failure counter gains that as an
  attribute.
- **FR-025**: The guide MUST gain the recipe "Resilience4j inside a command handler" (FR-021's result included), a page
  or section on classifying failures without markers and on per-command budgets, and updated limitations;
  `docs/agents` and `llms-full.txt` follow; the starter README lists the new properties.
- **FR-026**: `.kiro/specs/saga-forge-framework/design.md` MUST gain rule R34 and properties: Property 52 "a failure's
  classification is the first verdict of the configured classifiers, else the markers, else the sender's retryable
  types, and is the same for steps and the relay"; Property 53 "a non-saga outbox command that fails for good produces
  exactly one `CommandFailed` event, and a saga-scoped one produces none"; R19/Property 29 revised for classifiers.

### Key Entities

- **Failure classifier**: a policy that looks at a failure and its causes and says final, transient or nothing, naming
  the type that decided.
- **Classification result**: the classification plus where it came from (classifier, marker, retryable types, default)
  and the deciding type.
- **Command retry budget**: attempts and backoff for one outbox command type; declared on the type, overridable by
  configuration, else the transport's global budget.
- **Cause types**: the class names of a failure's cause chain, outermost first, bounded; recorded on command failures,
  compensation triggers and outcome triggers beside `causeType`.
- **`CommandFailed` event**: a framework event announcing that a non-saga outbox command was given up on; identity,
  command type, classification, cause types, deciding type, attempts.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: A domain rejection configured as final leads the sending saga to compensate after exactly 1 handler
  attempt, with no Saga Forge type in the domain module (the jMolecules example proves it).
- **SC-002**: Two outbox command types with different budgets are attempted 8 and 2 times respectively under continuous
  transient failure, in the same application.
- **SC-003**: A compensation can tell a wrapped domain rejection by its domain type in 100% of the shipped wrapper cases
  (application wrapper, proxy's undeclared-throwable wrapper).
- **SC-004**: A non-saga outbox command that fails for good produces exactly 1 `CommandFailed` event, also when the
  report is retried; a saga-scoped one produces 0.
- **SC-005**: With an open Resilience4j circuit breaker, a saga does not compensate while the command's budget lasts.
- **SC-006**: An adopter can delete its wrapper exceptions and its wrapper-to-domain-type mapping table: the examples and
  recipes show none.
- **SC-007**: With no classifier, budget or switch configured, every existing test passes unchanged (no behaviour
  change by default except `CommandFailed` events now being published).

## Assumptions

- Business meanings of failures (insufficient funds versus fraud) stay with the application; Saga Forge only knows
  final, transient and unclassified (the roadmap's first verdict table).
- Durable step retry backoff (G-005-01/-02) is not part of this feature; the step `@RetryPolicy` keeps its in-process
  wait.
- The relay's default for an `UNCLASSIFIED` outbox failure (retry within the budget) is kept; adopters who want
  "unclassified is final" for a command can list types or give it a budget of 1 attempt.
- `CommandFailed` carries no metadata, like outcome events (019 D6); correlation goes through the command identity,
  which a keyed sender can recompute (021). Unkeyed non-saga commands have a random identity, so their senders can
  correlate only by the command type.
- The Kafka transport is not built; when it is, it reuses the same classification composition and command budgets
  (recorded as a gap when this feature closes).
- A two-phase handler (remote call outside the transaction) stays deferred (G-ADOPT-17); `@CommandHandler(transaction =
  NONE)` stays rejected.
