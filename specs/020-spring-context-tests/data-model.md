# Data Model: Spring Context Tests Without a Database

**Feature**: `specs/020-spring-context-tests` | **Date**: 2026-11-27

This feature adds no persistent data and no schema change. Its "entities" are the types that hold Saga Forge's state in
memory for one application context, and the types that switch, drive and observe it. Visibility is part of the model:
the constitution's narrow-surface rule applies, so new public types are listed explicitly.

## Module `saga-forge-test` (existing, still core and runtime only)

### `InMemorySagaInfrastructure` — public final class, new

The in-memory adapters of one saga test, assembled once (R4).

| Member | Kind | Notes |
|---|---|---|
| `builder()` | static factory | Returns `Builder`. |
| `storage()` | `StorageProvider` | The existing `FixtureStorage`. |
| `contextStore()` | `SagaContextStore` | The existing `FixtureContextStore`, with the durable value check unless turned off. |
| `dispatcher()` | `EventDispatcher` | A view of `LoopBackTransport`. |
| `outbox()` | `Outbox` | A view of `LoopBackTransport` (`IN_TRANSACTION`, commands, scheduling). |
| `clock()` | `FixtureClock` | Already public. |
| `customize(SagaRuntime.Builder)` | method | Sets the runtime hooks: `commandInterceptor`, `retryPause(clock::advance)`, `logger`, `sagaIds`, `unitOfWorkIds`, `recovery(disabled)`. It sets no storage or delivery. |
| `snapshot()` | `Snapshot` | A memento of every participant: storage, context store, scheduled messages and, in the fixture, aggregates. |
| `deliverPending(EventReceiver, CommandReceiver)` | method | Drains the loop-back queue. It throws `IllegalStateException` past the bound. |
| `deliverDue(EventReceiver, CommandReceiver)` | method | Delivers what is due at `clock()` and drains after each delivery. |
| `fixture(SagaRuntime)` | `SagaFixture` | The fixture over an application-built, started runtime, in handler mode with no aggregate store (R9). |
| `reset()` | method | Clears all state, queues, recordings and counters, and puts the clock back to its start (R15). |

`InMemorySagaInfrastructure.Builder` sets `startingAt(Instant)`, `checkContextValues(boolean)`,
`outboxCommandAttempts(int)`, `metadataAccessor(MetadataAccessor)`, `maxDeliveries(int)` (default 10,000, at least 1)
and `aggregates(Set<Class<?>>, DomainTypes)`, which is the fixture-only aggregate store. It ends with `build()`.

`InMemorySagaInfrastructure.Snapshot` is a public interface with one method, `void restore()`. It restores every
participant in reverse registration order, as `FixtureTransactions` does today.

**Validation.** Builder arguments are checked like `SagaFixture.Builder`'s, failing with `IllegalArgumentException` and
its parameter name. `fixture(runtime)` requires a started runtime and may be called once.

**Thread-safety.** Participants keep their existing `synchronized` methods. Snapshot rollback is not isolated across
threads. The Spring side serialises transactions (R7, G-020-05).

### `SagaFixture` — public final class, changed

- `Builder.build()` assembles through `InMemorySagaInfrastructure` (no behaviour change; FixtureParityTest guards it).
- New `Then whenInvoking(Runnable action)`. It runs the action and records every handling report, command, outcome
  event and touched instance that the deliveries it caused produced, on any thread that delivers inside the recording.
  An exception from `action` propagates unchanged, and the recording is discarded.
- New `void reset()`, which delegates to the infrastructure's `reset()`.
- In a fixture attached to a context, `givenAggregates`, `aggregate`, record-and-answer mode and the `failCommand`
  rules throw `IllegalStateException` with the message "not available in a Spring context test: …" and a pointer to
  the Spring alternative.

### Package-private parts, changed

| Type | Change |
|---|---|
| `LoopBackTransport` | `drain`/`deliverDue` take `EventReceiver` and `CommandReceiver`. The bound comes from the builder. Recordings are reported through a sink. |
| `FixtureCommandInterceptor` | No longer reaches `FixtureTransactions` directly. Its failure rules get the rollback through `InMemorySagaInfrastructure`. |
| `FixtureTransactions` | Stays the fixture's boundary. It drives `Snapshot`s instead of a private participant list. |

## Module `saga-forge-spring-boot-test` (new)

Package `io.github.gkosharovdev.sagaforge.spring.test`. The public types are the first three rows, plus the
auto-configuration class, which is public for `ApplicationContextRunner`.

| Type | Visibility | Role |
|---|---|---|
| `@AutoConfigureSagaForgeTest` | public annotation (`TYPE`, `RUNTIME`, `@Documented`, `@Inherited`) | Switches the test mode on for a Spring test class (D9). No attributes in this feature. |
| `SagaForgeTestMode` | public final class | `initializer()` returns `ApplicationContextInitializer<ConfigurableApplicationContext>`, the programmatic switch. `fixture(ApplicationContext)` returns the context's `SagaFixture`. `BEAN_NAME` is the marker's name. |
| `SagaForgeTestAutoConfiguration` | public, `@AutoConfiguration(before = {all starter configurations})`, `@ConditionalOnBean(name = SagaForgeTestMode.BEAN_NAME)` | Defines the infrastructure, storage, context store, transaction-aware dispatcher and outbox, `TestTransactionBoundary`, `InMemoryTransactionManager` (`@ConditionalOnMissingBean(PlatformTransactionManager)`), the `@Primary` clock, the `SagaRuntimeCustomizer`, `SynchronousDelivery`, the `SagaFixture` bean and `TestModeBeanCheck`. It logs the startup line (FR-016). |
| `SagaForgeTestAutoConfigurationFilter` | package-private, `AutoConfigurationImportFilter` | Drops the four starter configurations when the marker is present (R3). |
| `SagaForgeTestContextCustomizerFactory` | package-private, `ContextCustomizerFactory` | Finds the annotation through `TestContextAnnotationUtils` (inherited, meta and nested) and returns a customizer that applies `initializer()`. Its `equals`/`hashCode` are by type, which keeps the cache key stable. |
| `SagaStateResetTestExecutionListener` | package-private, `TestExecutionListener` | Resets in `beforeTestMethod` when the marker is present (R15). Its order comes after Spring's dependency injection. |
| `InMemoryTransactionManager` | package-private, `extends AbstractPlatformTransactionManager` | A resourceless manager: begin, commit and rollback only run synchronizations. Its transaction object is a `SmartTransactionObject` holding a rollback-only flag that `doSetRollbackOnly` sets, so a failed participant makes the outer commit throw `UnexpectedRollbackException` as a production manager does (R5, amended 2026-11-30). |
| `TestTransactionBoundary` | package-private, `TransactionBoundary` | Over the context's `PlatformTransactionManager`: `REQUIRED`, or `REQUIRES_NEW` while delivering. It takes a snapshot on the first begin per Spring transaction, restores it on rollback, and holds the serialising lock (R5, R7). |
| `TransactionAwareEventDispatcher` | package-private, decorator | Defers dispatch to `afterCommit`, drops it on rollback, then triggers delivery (R6). |
| `TransactionAwareOutbox` | package-private, decorator | `committed(batch)` waits for the outer commit (R6). |
| `SynchronousDelivery` | package-private | Has the thread-local "delivering" flag. It drains with the customised `EventReceiver` and the runtime's `CommandReceiver` (R7, R10). |
| `TestModeBeanCheck` | package-private, `SmartInitializingSingleton` | Enforces FR-011 (R12). |

**Lifecycle.** The marker is registered by the initializer, and then the auto-configuration is created, before the
runtime. `SagaRuntimeLifecycle` starts the runtime as in production. `SynchronousDelivery` resolves the runtime lazily,
because the inbound listener may dispatch during startup, as 014 notes. Until the runtime has started, delivery queues
and does not drain. `SagaRuntimeLifecycle.start` is followed by one drain.

**State transitions of a delivery** (per calling thread):

```
idle ──dispatch outside tx──────────────► delivering ──queue empty──► idle
idle ──dispatch/committed inside tx──► staged ──afterCommit──► delivering
staged ──rollback──► idle (staged messages dropped, snapshot restored if taken)
delivering ──unit of work commits──► (messages queued, same loop continues)
delivering ──bound exceeded──► idle + IllegalStateException to the caller
```

## Module `saga-forge-spring-boot-starter` (existing)

| Type | Change |
|---|---|
| `SagaRuntimeCustomizer` (`runtime` package) | New public `@FunctionalInterface`: `void customize(SagaRuntime.Builder builder)`. |
| `SagaRuntimeConfiguration.sagaRuntime` | Takes `ObjectProvider<SagaRuntimeCustomizer>` and applies `orderedStream()` after its own settings, before `build()`. |

## Requirement traceability

| FR | Where |
|---|---|
| FR-001, FR-024 | new module, release profile |
| FR-002, FR-003, FR-004 | `@AutoConfigureSagaForgeTest`, `SagaForgeTestMode`, context customizer, no property (R2) |
| FR-005, FR-006, FR-009 | auto-configuration ordering and import filter (R1, R3) |
| FR-007 | unchanged starter analyzers, the test-mode misconfiguration suite |
| FR-008 | `InMemoryTransactionManager`, `TestTransactionBoundary` snapshot (R5) |
| FR-010 | `FixtureContextStore` value check |
| FR-011 | `TestModeBeanCheck` (R12) |
| FR-012, FR-013 | `SynchronousDelivery`, transaction-aware decorators, `maxDeliveries` (R6, R7) |
| FR-014, FR-015 | `SagaRuntimeCustomizer` hooks, `@Primary` clock (R8) |
| FR-016 | startup log line (R11) |
| FR-017 to FR-019 | `InMemorySagaInfrastructure.fixture`, `SagaFixture.whenInvoking` (R9) |
| FR-020 | reset listener, `SagaFixture.reset()` (R15) |
| FR-021, FR-022 | example context tests (R13) |
| FR-023 | docs tasks |
