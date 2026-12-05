# Research: Failure Policy for Outbox Commands

**Feature**: `specs/022-outbox-failure-policy` | **Date**: 2026-12-05 | **Spec**: [spec.md](spec.md)

Every finding below was checked against master on 2026-12-05 (after 021's merge, `01fe3e3`). Paths are relative to
the module's `src/main/java/io/github/gkosharovdev/sagaforge/`.

## R1: Where classification happens today

- **Decision**: replace the three marker-only call sites with one core composition, `FailureClassifiers`.
- **Findings**:
  - `core.failure.FailureClassification.of(Throwable)`: the marker walk (Error → `UNCLASSIFIED`; first `FinalFailure`
    or `TransientFailure` along the cycle-safe cause chain; both → final).
  - `runtime.internal.FailureClassifier.classify(failure, policy)` (package-private): markers, then the step's
    `retryOn`. Callers: `AttemptLoop` (twice), `RecordCompensationFailure` (with the default one-attempt policy).
  - `transport.inmemory.internal.Relay.commandFailed`: `FailureClassification.of(failure)`; anything not `FINAL` is
    retried until `settings.maxAttempts()`.
  - `test.LoopBackTransport` line 362: same as the relay, with `outboxCommandAttempts`.
- **Rationale**: one composition in core, used by all three, is what D3 ("one classification") needs and keeps the
  transport core-only (Principle I).
- **Name clash**: the runtime's internal `FailureClassifier` is deleted; its `retryOn` rule moves into
  `FailureClassifiers.classify(failure, retryOn)`. The public SPI takes the name, which is the familiar one (Spring
  Retry's `Classifier`, Spring Batch's `SkipPolicy`/`RetryPolicy` classifiers, Polly's `ShouldHandle`).
- **Alternatives**: a classifier only in the transport (steps would disagree with the relay, D3 rejected); changing
  `FailureClassification.of` to consult a global registry (static state, untestable, rejected).

## R2: Classifier contract and composition

- **Decision**: `FailureClassifier` is a functional interface `Optional<FailureVerdict> classify(Throwable failure)`;
  `FailureVerdict(classification, decidingType)` allows only `FINAL` and `TRANSIENT`. `FailureClassifiers` holds an
  ordered, immutable list and classifies in this order (D1):
  1. `Error` → `UNCLASSIFIED`, source `NONE`, classifiers not asked (spec Edge Cases).
  2. Each classifier in order; the first non-empty verdict wins. A classifier that throws a `RuntimeException` is
     skipped and logged once per call (`saga.failure.classifier.failed classifier=<class>`), through
     `System.Logger` (JDK only).
  3. The marker walk (`FailureClassification.of`), deciding type = the marked element's class.
  4. The sender's `retryOn` types over the cause chain → `TRANSIENT`.
  5. Otherwise `UNCLASSIFIED`, source `NONE`.
- **Result**: `ClassifiedFailure(classification, source, causes)` with `ClassificationSource` `CLASSIFIER`, `MARKER`,
  `RETRY_ON`, `NONE`, and `FailureCauses` (R6). `FailureClassifiers.none()` reproduces today's results exactly
  (SC-007, a parity property test over generated chains).
- **Composition like `DomainTypes`** (016): `FailureClassifiers.of(List<FailureClassifier>)`, `none()`; no
  mutable registry.
- **Alternatives**: a `Predicate<Throwable>` per classification (two lists, no deciding type, rejected); letting a
  classifier see only one element at a time (cannot express "the wrapper's cause decides", rejected by D2); markers
  before classifiers (the domain cannot carry markers, but the reverse case, a marker contradicting configuration,
  is the application's explicit choice; D1 kept).

## R3: The shipped type-list classifier

- **Decision**: `ExceptionTypeClassifier` in core, built with `finalOn(Class...)` and `transientOn(Class...)`.
  Walks the cause chain outermost first; the first element that is an instance of a listed type decides; at one
  element, a final type wins over a transient one. Construction rejects `Error` types, nulls, and a type listed in
  both lists.
- **Rationale**: it is the SF-14 fix with no Saga Forge type in the domain; matching any chain element finds a domain
  rejection inside `UndeclaredThrowableException` or an application wrapper (SC-003).
- **Alternatives**: exact-class matching (misses subclasses, rejected); innermost-first (a deliberate wrapper that is
  itself listed would be ignored, rejected).

## R4: A per-command retry budget

- **Decision**: `@Command` gains `RetryPolicy[] retry() default {}`. Empty means "the transport's global settings";
  one element is the command's budget; more than one is a scanner error. Scanner rule **R34**: `retry` is allowed only
  with `delivery = OUTBOX`; its values are validated as R19 validates a step's (attempts ≥ 1, backoff values,
  multiplier, `retryOn` without `Error` types); the in-process `maxTotalRetryBackoff` check does **not** apply (the
  relay's waits are due times in the store, not sleeps).
- **Why an array**: `RetryPolicy.maxAttempts()` defaults to 1, so a non-array member would need a sentinel that breaks
  R19's "at least 1". An empty array as "absent" is the standard Java idiom for optional annotation members (JPA
  `@Table(indexes = {})`, Spring `@AliasFor` usage).
- **Resolution in the relay**: `CommandRetryBudgets` (transport-internal) resolves per payload class, cached:
  1. `TransportSettings.commandRetry` override for the class name (the starter's property), else
  2. the class's `@Command(retry = ...)`, else
  3. the global `maxAttempts`/`initialBackoff`/`maxBackoff`.
  The budget's `retryOn` (from the annotation only) feeds `FailureClassifiers.classify(failure, retryOn)`.
- **Backoff**: a declared budget uses `RetryPolicy`'s formula `min(initial * multiplier^(k-2), cap)`; the global
  budget keeps the relay's existing `Backoff.after`. Both become due times via `MessageStore.recordFailure`.
- **Starter property**: `saga-forge.transport.commands[<fully.qualified.Type>].max-attempts`, `initial-backoff`,
  `multiplier`, `max-backoff` (a `Map<String, CommandRetryProperties>`; brackets keep the dots of the class name).
  Startup fails (`SagaForgeConfigurationException`, analysed) when a key names a type that is not an outbox command
  in the collected model.
- **Fixture**: a declared budget's `maxAttempts` replaces `outboxCommandAttempts` for that type; waits advance the
  `FixtureClock` as step retry waits do.
- **Alternatives**: `@RetryPolicy` directly on the command type (needs `@Target(TYPE)` on an annotation documented as
  member-only, and splits the outbox declaration over two annotations; rejected); a separate `@CommandRetry`
  annotation (a look-alike of `@RetryPolicy`, G-ADOPT-11's point (4); rejected); property only (no compile-time
  default next to the type; rejected).

## R5: Steps share the classification, not the default

- **Decision**: `AttemptLoop` and `RecordCompensationFailure` call `FailureClassifiers.classify(failure, retryOn)`
  with the step's `retryOn`; an `UNCLASSIFIED` result keeps leading to `FAILED` (D3). The runtime builder gains
  `failureClassifier(FailureClassifier)` (repeatable, call order) or `failureClassifiers(FailureClassifiers)`.
- **Consequence**: a classifier that calls a step's exception `FINAL` now compensates (when a unit of work committed)
  where the step formerly ended `FAILED`; that is the intended effect and is covered by Property 52.

## R6: Recording the cause chain

- **Decision**: a new core value `FailureCauses(List<String> types, boolean truncated, String decidingType)`, at most
  16 types, outermost first, stopping at the first repeat (cycle) or the bound (`truncated = true`).
  `FailureCauses.of(Throwable, decidingType)`. Added as a component to:
  - `core.spi.CommandFailure` (relay → runtime report),
  - `core.spi.SagaFailure` (which `CompensationTrigger.failure()` carries),
  - `core.outcome.OutcomeTrigger` (built from the trigger or the `SagaFailure`),
  - the new `CommandFailed` event (R7).
  `causeType` stays everywhere (outermost, unchanged); old constructors remain and give `FailureCauses.unknown(causeType)`
  (one type, no deciding type).
- **Persistence** (spec FR-012 said "none expected"; corrected here): `SagaFailure` is stored in columns of
  `saga_instance` and `saga_lifecycle_history` (`failure_step_name` … `failure_attempts`), so the chain needs a
  column. **V7** `V7__failure_causes.sql` adds `failure_causes JSONB` (nullable) to both tables; `schema.sql`,
  `schema-upgrade-022.sql`, `schema-levels/V7.json` follow (AGENTS.md schema rule). The JSON columns that embed a
  `SagaFailure` (`pending_retry`, `compensation_trigger`) gain a `causes` key; absent → `unknown(causeType)` on read.
  The Modulith interop store needs nothing (it stores messages, not instances).
- **Alternatives**: chain only on `CompensationTrigger` (no migration, but a step failure that ends `FAILED` and its
  `SagaFailed` outcome would lack it; rejected); full exception serialisation (messages and stack traces may hold
  personal data; 012 decided against; rejected).

## R7: `CommandFailed` for non-saga commands

- **Decision**: route every given-up outbox command through `CommandReceiver.receiveFailure` (today only saga-scoped
  ones). The runtime's `CommandFailureHandler` then:
  - saga-scoped → unchanged (012);
  - not saga-scoped → a new standalone work `ReportCommandFailure` in one `UnitOfWork`: it runs the transport's
    set-aside callback in the transaction and announces a `CommandFailed` framework event, which the unit of work
    appends last to `events` and `recordedEvents`, as it does an outcome event (011). With `CommandFailed` events
    switched off, the work only sets aside (today's behaviour, now via the runtime).
- **Why through the runtime**: it reuses the outbox (Postgres log, Modulith registry), the starter's
  `ApplicationEventPublishingOutbox` (so Spring listeners and `@ApplicationModuleListener`s get it), the fixture and
  020's test mode, and `UnitOfWorkBoundaryTest` (every write through `UnitOfWork`). The relay stays free of event
  construction.
- **Exactly once per command**: the set-aside and the event are in one transaction; a failed report rolls both back
  and the relay retries the report (012 C4). Once set aside, the message is never leased again. The event's
  `eventId` (`<commandId value>:FAILED`) lets at-least-once listeners deduplicate deliveries.
- **Delivery**: `EventRouter.receive` treats a delivered `CommandFailed` like a `SagaOutcome` (handed to no saga, no
  error). `OrderingKeys` gives it no ordering key beyond its own id (no saga to order by).
- **Unreadable payload**: the relay reports it with `FINAL` and causes `[UnreadableMessageException]`; the command type
  comes from the stored `CommandId` (spec Edge Case settled: a `CommandFailed` is produced).
- **Switch**: `SagaRuntime.Builder.commandFailedEvents(boolean)` (default `true`), starter
  `saga-forge.command-failed-events.enabled`, `SagaFixture.Builder.commandFailedEvents(boolean)`.
- **Compatibility**: a host `CommandReceiver` that is not the runtime keeps the SPI's default `receiveFailure`, which
  only runs the set-aside callback; the relay's observable behaviour for it is unchanged.
- **Alternatives**: the relay appends the event to the store itself (bypasses the outbox decorators, so Spring
  listeners would not see it without a second path; rejected); a callback SPI `CommandFailureListener` (a second
  notification mechanism next to events; rejected as boutique).

## R8: Resilience4j

- **Findings**: Resilience4j 2.3.0 is the current line; `CallNotPermittedException`
  (`resilience4j-circuitbreaker`) and `BulkheadFullException` (`resilience4j-bulkhead`) are the fail-fast rejections.
  Spring Boot 4.1 does not manage Resilience4j's version; `resilience4j-spring-boot3` targets Boot 3 and its
  compatibility with Boot 4.1 is unverified.
- **Decision**: the starter declares `resilience4j-circuitbreaker` and `resilience4j-bulkhead` 2.3.0 as optional
  dependencies. `Resilience4jFailureConfiguration` (`@ConditionalOnClass(CallNotPermittedException.class)`, property
  `saga-forge.failures.resilience4j.enabled`, default `true`) registers a `FailureClassifier` bean calling either
  exception `TRANSIENT`, ordered last among classifiers. `ignoreExceptions` are not read (D8).
- **Advice test** (FR-019): a starter test with `resilience4j-spring6` (test scope) aspects on a class-proxied
  `@CommandHandler` bean (`@CircuitBreaker` on the handler method): the advice runs once per handling, and an open
  breaker leads to the relay's backoff. If `resilience4j-spring-boot3` auto-configuration fails on Boot 4.1, the test
  registers the `resilience4j-spring6` aspect and registries by hand, and memory.md records the incompatibility.
- **T002 outcome (2026-12-05)**: the advice test does not depend on `resilience4j-spring-boot3`. Spring Boot 4 split
  `spring-boot-autoconfigure` and moved Actuator packages, which `resilience4j-spring-boot3` 2.3.0 compiles against;
  rather than pin the test to an unsupported auto-configuration, the test registers `resilience4j-spring6`'s
  `CircuitBreakerAspect` and a `CircuitBreakerRegistry` by hand with `@EnableAspectJAutoProxy`. What it proves (advice
  on a class-proxied handler bean runs once per handling) is independent of how the aspect was registered. Whether
  `resilience4j-spring-boot3` starts on Boot 4.1 is left to Resilience4j (recorded as G-022-07).
- **Spring Framework 7's own resilience** (`@Retryable`, `@ConcurrencyLimit`, `org.springframework.core.retry`): not
  adapted here; the recipe mentions the same multiplication rule applies. Recorded as a gap (G-022-03).

## R9: JDK interface proxies of handler beans

- **Finding**: `SpringHandlerInstanceProvider.instanceOf` calls `beanFactory.getBean(handlerType)`; `verify` checks
  bean names by type, which the bean definition's predicted type satisfies, so a JDK proxy passes `verify` and fails
  at the first handling (`BeanNotOfRequiredTypeException`, 020's `TestModeHandlerProxyTest`).
- **Decision** (D7): `verify` also resolves the single bean instance (it runs from `SagaRuntimeLifecycle.start`, after
  singletons exist) and fails with `SagaForgeConfigurationException` when `!hostType.isInstance(bean)`: message names
  the bean, the host class and the proxy's interfaces; action "use class-based proxies
  (`spring.aop.proxy-target-class=true`, Spring Boot's default) or remove the interface-based proxy".
  `TestModeHandlerProxyTest`'s JDK-proxy case changes from "fails at first handling" to "fails at startup".
- **Alternatives**: invoking through the interface (`getBean(name)` and `Method` lookup on the proxy's interface:
  handlers on aggregates and constructors cannot work that way, and a second invocation path is untested surface;
  rejected).

## R10: The outbox post-processor (G-020-10)

- **Finding**: `ApplicationEventsConfiguration.InTransaction.sagaForgeApplicationEventPublishingOutbox` returns
  `new ApplicationEventPublishingOutbox(outbox, publisher)`, dropping every other interface of the bean.
- **Decision**: `ApplicationEventPublishingOutbox.wrap(outbox, publisher)` returns a variant that also implements
  `EventDispatcher` (delegating `dispatch` to the bean) when the bean is one. A bean implementing any other
  `core.spi` interface besides `Outbox`/`EventDispatcher` (for example `MessageStore`, `CommandReceiver`) fails at
  startup with a message naming the two-bean rule. This narrows D9 ("any other role") to the one combination found in
  practice; the rest is refused loudly rather than silently broken.
- **Alternatives**: a JDK dynamic proxy over all of the bean's `core.spi` interfaces (generic but untested surface for
  combinations nobody uses; rejected).

## R11: An outbox handler's transaction and a lazy `DataSource` (G-ADOPT-17)

- **Finding**: `CommandReceiver.receive` → standalone `UnitOfWork` → `begin()` (Spring
  `DataSourceTransactionManager` via `SpringTransactionBoundary`) → handler → `OutboxCommand.inTransaction` (the
  consumed mark) → commit. A standalone unit of work issues no statement before the handler (no instance lock read).
  With a plain pooled `DataSource`, `begin()` takes a connection at once.
- **Decision**: a container test in the starter (`LazyConnectionContainerTest`): Postgres, Hikari, a
  `LazyConnectionDataSourceProxy` in front of the pool for the transaction manager; a service handler blocks on a latch
  before its first statement; the test reads `pg_stat_activity` for `idle in transaction` backends and Hikari's active
  count while the handler waits. Expected: no connection is held during the wait for a service handler; an aggregate
  handler (loaded first) holds one. The recipe states the measured result; G-ADOPT-17 is updated either way.
- **Risk**: Spring's `DataSourceTransactionManager` may fetch the connection at `begin()` to set isolation or
  read-only flags even through the proxy (the proxy defers until a statement only for default settings). The test
  settles it; no production change is planned here.

- **Result (2026-12-05, `LazyConnectionContainerTest`, Postgres 16, Hikari 7, pgjdbc)**: while a service handler of an
  outbox command waits before its first statement, a plain Hikari `DataSource` pins one pool connection (active count
  ≥ 1) but the backend is `idle`, not `idle in transaction`: pgjdbc sends `BEGIN` only with the first statement, so no
  lock or snapshot is held, only the pool slot. With a `LazyConnectionDataSourceProxy` as the application's
  `DataSource`, nothing is taken from the pool until the first statement (active 0, idle in transaction 0). The risk
  is pool exhaustion under slow remote calls, not a long database transaction. An aggregate handler loads its
  aggregate first, so it holds a connection and an open transaction either way (not measured, follows from the load).

## R12: Observability

- **Decision**: the relay's delivery span gains `saga_forge.command.classification.source` and
  `saga_forge.command.deciding_type`; the counter `saga_forge.command.failures` gains `classification.source`; the
  runtime's attempt span gains the same two attributes for steps. `saga.transport.setAside` and the runtime's
  `saga.step.failed` diagnostics append `source=` and `decidedBy=`. The `sagaforge` Actuator endpoint gains a
  `failures` object: the classifiers in order (class names) and the command budgets in force (type → attempts,
  origin `annotation`/`property`). No new metric beyond attributes.

## R13: Modulith interop

- **Finding**: under interop the relay runs over `ModulithMessageStore`, whose transactional set-aside exists since 012;
  events are stored as Modulith publications.
- **Decision**: classification, budgets and `CommandFailed` work unchanged there; no startup refusal (spec Edge Case
  settled). The interop acceptance suite gains one `CommandFailed` case.

## R14: Property and rule numbering

- R34 (command retry budget) after 019's R33; Property 52 (classification precedence and sharing) and Property 53
  (`CommandFailed` exactly once, none for saga-scoped) after 021's Property 51; R19/Property 29 text revised to name
  classifiers.

## Gaps to record when this feature closes

- G-022-01: classifiers are passed separately to the runtime and the transport builders in hand-assembled hosts; they
  can diverge (the starter passes one list to both).
- G-022-02: `CommandFailed` carries no metadata (019 D6); an unkeyed non-saga command can be correlated only by type.
- G-022-03: no adapter for Spring Framework 7's `@Retryable`/`@ConcurrencyLimit`.
- G-022-04: the outbox post-processor keeps only the `EventDispatcher` role; other combinations are refused.
- G-022-05: a command budget's `retryOn` comes from the annotation only, not from the property.
- G-022-06: the Kafka transport must reuse the composition and budgets (with G-021-04).
- G-022-07: `resilience4j-spring-boot3` auto-configuration is not tested on Spring Boot 4.1; the advice test registers
  `resilience4j-spring6`'s aspect by hand.
