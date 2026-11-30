# Research: Spring Context Tests Without a Database

**Feature**: `specs/020-spring-context-tests` | **Date**: 2026-11-27

Each section records a decision, why it was taken, and the alternatives that were rejected. The starting point is the
code on `master` after 019: the starter's auto-configurations (`saga-forge-spring-boot-starter`), the fixture's
package-private in-memory parts (`saga-forge-test`), and the Spring example's container test.

## R1 — How the starter is told what to assemble

**Facts.** `SagaRuntimeConfiguration` takes `StorageProvider`, `SagaContextStore`, `TransactionBoundary`,
`EventDispatcher`, `Outbox` and `Clock` as beans through `ObjectProvider`s. Three configurations assemble storage and
delivery:
- `SpringTransactionConfiguration` needs a `DataSource` and a `PlatformTransactionManager`.
- `PostgresStorageConfiguration` needs a `DataSource` and a `TransactionBoundary`. Its `SchemaInitializer` bean runs
  `initialize()` as soon as it is created.
- `InMemoryTransportConfiguration` needs a `MessageStore`.

`ModulithInteropConfiguration` builds a `MessageStore` over Modulith's registry. The `sagaforge` endpoint and its health
indicator need an `InMemoryTransport` bean.

**Decision.** `SagaForgeTestAutoConfiguration` is ordered `before` every starter configuration and defines
`StorageProvider`, `SagaContextStore`, `TransactionBoundary`, `EventDispatcher`, `Outbox` and a `@Primary` `Clock`. It
defines no `MessageStore` and no `InMemoryTransport`, so the relay, `TransportLifecycle`, the `sagaforge` endpoint and
its health indicator are not created. An `AutoConfigurationImportFilter` (R3) removes `PostgresStorageConfiguration`,
`ModulithInteropConfiguration`, `InMemoryTransportConfiguration` and `SpringTransactionConfiguration` while the test mode
is on. That way an application `DataSource` can never trigger Saga Forge's schema initialisation (FR-005, FR-009).

**Alternatives.**
- Relying on `@ConditionalOnMissingBean` alone. Rejected: `PostgresStorageConfiguration` would still match on an
  application `DataSource`, and its `SchemaInitializer` would touch the database.
- Adding `spring.autoconfigure.exclude` entries from an initializer. Rejected: it would have to merge with the
  application's own list in a property it owns.
- New class-level conditions on the starter's configurations that name the test mode. Rejected: the production starter
  would then know about a test artifact.

## R2 — Activation: one marker, two ways in

**Decision.**
- Both ways in register the same marker singleton, `SagaForgeTestMode`, before the context refreshes. Everything else
  depends on that marker: `@ConditionalOnBean` on the auto-configuration, and the import filter checking
  `containsBean`.
  - **Annotation.** `@AutoConfigureSagaForgeTest` is read by a `ContextCustomizerFactory` registered in the module's
    `META-INF/spring.factories`, which is how Spring's own `@MockitoBean` support hooks in. The customizer takes part
    in the context-cache key, so contexts with and without the test mode are never shared.
  - **Programmatic.** `SagaForgeTestMode.initializer()` returns an `ApplicationContextInitializer`, for
    `SpringApplicationBuilder.initializers(...)` and `ApplicationContextRunner.withInitializer(...)`.
- No property switches the test mode on (FR-004). A typo in `application.properties` therefore cannot enable in-memory
  storage, and the starter's configuration metadata stays free of it.

**Alternatives.**
- A property such as `saga-forge.test.enabled`. Rejected under D1: it would be one line of production configuration away.
- `@ImportAutoConfiguration` on the annotation. Rejected: it serves only the annotation path, and this repository's own
  tests cannot use it, because they cannot run `SpringExtension` (G-008-04).

## R3 — Removing the starter's storage and transport configurations

**Decision.** `SagaForgeTestAutoConfigurationFilter implements AutoConfigurationImportFilter, BeanFactoryAware` is
registered under `org.springframework.boot.autoconfigure.AutoConfigurationImportFilter` in `spring.factories`. It drops
the four configurations named in R1 when the bean factory contains the marker, and does nothing otherwise. Spring Boot
uses the same SPI for its own `OnClassCondition` filtering.

**Alternative.** A `BeanFactoryPostProcessor` that removes bean definitions after the fact. Rejected: it is fragile, and
it is not known practice.

## R4 — Reusing the fixture's parts without making them API

**Facts.** `FixtureStorage`, `FixtureContextStore`, `ScheduledMessages`, `LoopBackTransport`,
`FixtureCommandInterceptor` and `FixtureLogger` are package-private in `io.github.gkosharovdev.sagaforge.test`.
`SagaFixture.Builder.build()` assembles them with `FixtureTransactions`, which is the only driver of their
`Participant` snapshot/restore contract. The constructor of `SagaFixture` is private.

**Decision.**
- One public assembly class, `InMemorySagaInfrastructure`, goes in the same package. It holds the in-memory parts, and
  it is the only new public type in `saga-forge-test`. It exposes:
  - **Plug-ins:** the storage provider, the context store, the loop-back dispatcher and outbox, the clock and the
    runtime hooks.
  - **Rollback:** `snapshot()` returns a `Snapshot` (a memento) with `restore()`. The Spring side drives the rollback
    through it.
  - **Delivery:** `deliverPending` and `deliverDue` take an `EventReceiver` and a `CommandReceiver`.
  - **Expectations:** `fixture(SagaRuntime)` returns a `SagaFixture` over an application-built runtime (R9).
- `SagaFixture.Builder.build()` is rewritten on top of `InMemorySagaInfrastructure`. The fixture therefore becomes the
  second caller of the new abstraction, as the constitution requires. `FixtureParityTest` and the whole fixture suite
  are its regression tests. Spring is still not a dependency of `saga-forge-test`.

**Alternatives.**
- A split package (Spring classes declared in `io.github.gkosharovdev.sagaforge.test` inside the new jar). Rejected: it
  relies on package-private access across jars. It breaks under JPMS and confuses Javadoc.
- Making each part public. Rejected: six types of surface where one assembly suffices.
- Copying the parts into the Spring module. Rejected under SC-007 and G-009-02.

**Name rating.** "Infrastructure" is the DDD layer name for persistence and messaging adapters (Evans; the architecture
document's vocabulary), so `InMemorySagaInfrastructure` reads as "the in-memory adapters for sagas": well known. Two
candidates were rejected:
- `SagaTestHarness`: it collides with 002's test-only harness in core's published test-jar.
- `SagaTestKit`: Akka's TestKit is a different thing.

## R5 — Transactions: the application's, or an in-memory one

**Facts.** `SpringTransactionBoundary` joins the active Spring transaction (`PROPAGATION_REQUIRED`), but it requires a
`DataSource`, because `resource(Connection.class)` serves Postgres. `FixtureTransactions` cannot join anything: its
`begin()` refuses a nested transaction.

**Decision.**
- **No manager in the application.** When the application defines no `PlatformTransactionManager`, the test mode
  defines `InMemoryTransactionManager extends AbstractPlatformTransactionManager`. It holds no resource. Begin, commit
  and rollback only drive Spring's synchronizations. Spring Batch's `ResourcelessTransactionManager` is the familiar
  precedent. This is Spring's documented extension point for a transaction manager (every `PlatformTransactionManager`
  in Spring extends it), which justifies the inheritance, as the constitution's Development Workflow asks.
- **Saga Forge's boundary.** In either case Saga Forge's `TransactionBoundary` is the test module's
  `TestTransactionBoundary`, over whichever `PlatformTransactionManager` the context has.
  - It begins `PROPAGATION_REQUIRED`, so it joins the application's transaction as production does (D3).
  - During synchronous delivery it begins `PROPAGATION_REQUIRES_NEW` (R7).
  - On the first begin inside a Spring transaction, it takes a `Snapshot` of the infrastructure. It binds the snapshot
    as a transaction resource and registers a `TransactionSynchronization` that restores it after a rollback.
  - Its `resource(...)` is always empty.
- **Rollback-only, as in production (amended 2026-11-30, G-ADOPT-13).** When a unit of work that joined the
  application's transaction fails, the runtime calls `setRollbackOnly` before rethrowing (`EngineCommandGateway`), and
  `AbstractPlatformTransactionManager` then calls `doSetRollbackOnly` on the participating transaction. Its default
  throws `IllegalTransactionStateException`, so a manager that only overrides begin, commit and rollback would fail
  where production rolls back. `InMemoryTransactionManager` therefore overrides `doSetRollbackOnly` and
  `doCleanupAfterCompletion`, and its transaction object implements `SmartTransactionObject`, so the outer commit
  throws `UnexpectedRollbackException`. A test proves the same outcome under the in-memory manager, under an
  application manager, and, in a container case, under Postgres, which also confirms G-ADOPT-13 (until now reasoned
  from code only).
- **What a rollback restores.** It discards Saga Forge's instances, history, context values and scheduled messages of
  the rolled-back transaction (FR-008). An application transaction that never begins Saga Forge's boundary takes no
  snapshot. Its dispatched events are staged (R6), so they are dropped on rollback.

**Alternatives.**
- Giving `SpringTransactionBoundary` a constructor without a `DataSource`. Rejected: it would still need a per-call
  propagation switch for R7, so the starter's production class would grow test-only behaviour.
- Driving `FixtureTransactions` from Spring. Rejected: it cannot join an outer transaction.

## R6 — Staging delivery until the application's transaction commits

**Facts.** `InboundSagaEventListener` (014), outside a unit of work, calls `EventDispatcher.dispatch(event)` inside the
application's `@Transactional` method. With Postgres, the message row lives in that transaction. `LoopBackTransport`
queues `dispatch` at once. For outbox batches, it queues on `committed(batch)`, which the runtime calls after *its*
boundary commits. When that boundary joined an outer transaction, the outer transaction has not committed yet.

**Decision.** Two decorators in the test module wrap the loop-back transport, following the `TransactionAware…`
naming of Spring's `TransactionAwareCacheDecorator`:
- `TransactionAwareEventDispatcher`: while a Spring transaction synchronization is active, it defers
  `dispatch(event)` to `afterCommit` and drops it on rollback.
- `TransactionAwareOutbox`: `store(batch)` passes straight through, and `committed(batch)` is deferred to the outer
  transaction's `afterCommit`.

The Outbox decorator is registered as its own bean, so the starter's `ApplicationEventPublishingOutbox` post-processor
wraps it as in production. Recorded events still reach Spring and Modulith listeners inside the unit of work (008).

**Alternative.** Teaching `LoopBackTransport` about Spring. Rejected: it would bring Spring into `saga-forge-test`.

## R7 — Synchronous delivery: when and on which thread

**Decision.**
- **Where delivery runs.** The calling thread delivers, in a `SynchronousDelivery` component of the test module (also
  in FR-012):
  - right after a staged dispatch or a deferred `committed` is released in `afterCommit`
  - right after a dispatch outside any transaction
  - after the clock moves (R8)
- **Draining.** It calls `InMemorySagaInfrastructure.deliverPending` with the customised `EventReceiver` (R10) and the
  runtime's `CommandReceiver` until the queue is empty.
- **Reentrancy.** A thread-local flag makes delivery re-entrant-safe. A unit of work that commits during delivery
  queues its messages, and the outer loop picks them up.
- **Transactions during delivery.** Delivery inside `afterCommit` must not join the completing transaction. Spring's
  `TransactionSynchronization.afterCommit` documentation warns that resources are still bound there. So while the flag
  is set, `TestTransactionBoundary` begins `PROPAGATION_REQUIRES_NEW`.
- **Bound.** The bound per call is the loop-back's `MAX_DELIVERIES` (10,000, made configurable for FR-013 through the
  infrastructure builder). Exceeding it fails the call with the last message type.
- **Exceptions.** Delivery reports exceptions as the relay would. A saga failure is a handling result, not an
  exception. An exception from application code called inside delivery (an outbox command handler) is recorded as an
  outbox failure and retried up to `outboxCommandAttempts`, as in the fixture. The test mode sets that from
  `saga-forge.transport.max-attempts`, read with Spring's `Binder` into the starter's `TransportProperties` (whose
  default applies when unset), because the transport configuration that normally binds it is filtered out (R3). A
  transient failure, such as an open circuit breaker, is thus retried as often as the relay would, without backoff
  (G-012-05). Every give-up, saga-scoped or not, is recorded for the test view's `expectCommandSetAside` (FR-017a)
  (amended 2026-11-30). An exception thrown by the application's
  own listener on its own thread reaches the caller unchanged (spec edge case).
- **Concurrency.** `TestTransactionBoundary` serialises Saga Forge transactions with one fair lock. The lock is taken on
  the first begin in a Spring transaction and released after completion, with a 10-second acquisition timeout that
  fails with a message naming both threads. Snapshot rollback is not isolated between concurrent transactions. The
  lock keeps it correct, at the price of serialising Saga Forge's writes across threads. Production storage is not
  serialised this way, so this is recorded as G-020-05.

**Alternatives.**
- Delivering in `afterCompletion`. Rejected: same bound-resources problem, and the commit outcome would have to be
  checked by hand.
- Overriding `doCleanupAfterCompletion` in `InMemoryTransactionManager`. Rejected: it works only when the test mode
  supplies the manager, not when the application has its own.
- Running a real `InMemoryTransport` relay over `InMemoryMessageStore`. Rejected: that store lives only in the
  transport's test-jar, and it needs polling, which is what D5 avoids.

## R8 — Time, retries, recovery and ids

**Decision.**
- **Runtime hooks.** A new starter extension point, `SagaRuntimeCustomizer` (R11), lets the test mode set the runtime
  hooks the starter does not expose:
  - `retryPause(clock::advance)` (FR-014)
  - `commandInterceptor(...)` (the fixture's recorder of commands)
  - `logger(...)` (the fixture's log capture)
  - `sagaIds`/`unitOfWorkIds` (`saga-N`, `uow-N`, reset per test)
  - `recovery(settings.withEnabled(false))` (FR-015)
- **Clock.** The `@Primary` clock bean is the infrastructure's `FixtureClock`, so the starter's `getIfUnique` chooses it
  over an application `Clock`. The test advances time through `SagaFixture.whenTimeElapses`/`whenTimeReaches`, which
  call `deliverDue` (US4). Application code that injects its own non-primary `Clock` does not see the test's time. The
  guide documents this.

## R9 — Expectations in a context test: the fixture, attached to the context

**Decision.**
- **The test view is a `SagaFixture`.** `InMemorySagaInfrastructure.fixture(runtime)` creates it over the
  context-built runtime, in handler mode, with no aggregate store. The test injects it (`@Autowired SagaFixture
  sagas`), or takes it from the context with the programmatic switch. Every expectation, error type and message style
  is reused (FR-017, FR-018).
- **One addition: `SagaFixture.whenInvoking(Runnable action)`.** It runs application code and returns a `Then` over
  everything that code caused: reports, commands, outcome events, touched instances. Recording is a thread-bound scope
  that the infrastructure's delivery reports into.
- **What applies in a context.**
  - `when(event)` and `given(events...)` dispatch through the transaction-aware dispatcher, as an application publish
    outside a transaction would.
  - `givenAggregates`, `aggregate(...)`, record-and-answer and `failCommand` rules throw `IllegalStateException`
    naming the Spring way instead (D8). Failure rules stay possible later through the interceptor (not in scope).

**Alternatives.**
- A new `SagaTester` type that wraps `Then`. Rejected: a second vocabulary for the same expectations.
- Reading state only through `SagaOperations`. Rejected: no expectations, no error messages (US3).

**Name rating.** `whenInvoking` follows the fixture's `when…` family. Two shorter options were rejected:
- `when(Runnable)`: it is ambiguous with `when(Object)` for method references.
- `whenCalling`: equally clear, but less common in test DSLs.

## R10 — Event receiver decorators and outbox command delivery

**Facts.** `TransportLifecycle` applies `EventReceiverCustomizer` beans to the runtime before it hands the receiver to
the relay. The loop-back's `drain` calls `runtime.receive(...)` and `runtime.commandReceiver()` directly.

**Decision.**
- `deliverPending`/`deliverDue` take an `EventReceiver` and a `CommandReceiver` instead of the runtime. The fixture
  passes the runtime itself.
- The test mode passes the runtime decorated by the context's `EventReceiverCustomizer`s, in order, so receiver
  decorators keep working (spec edge case).

## R7a — Asynchronous listeners and proxied handlers (amended 2026-11-30)

**Asynchronous listeners.** Spring Modulith's `@ApplicationModuleListener` is `@Async`
`@TransactionalEventListener(AFTER_COMMIT)` with `@Transactional(REQUIRES_NEW)`. An adopter's policies use it (booking-
service). It runs on the application's task executor, so synchronous delivery (R7), which works on the calling thread,
does not cover it: the call returns before the policy and the saga work it causes. **Decision:** the test mode does not
change the application's executor (that would change the application under test). The guide shows two remedies, a
`SyncTaskExecutor` named `applicationTaskExecutor` in the test configuration, or awaiting the listener (Modulith's
`Scenario`), and `TestModeModulithTest` proves the first: an `@ApplicationModuleListener` policy that sends a command
has run when the call returns. Recorded as G-020-08. **Rejected:** replacing the executor automatically (surprising,
and Spring's executor is the application's), and a polling helper (contrary to D5).

**Proxied handler beans.** `SpringHandlerInstanceProvider` hands the runtime the bean the context holds, so advice on a
handler bean (Spring AOP, `@Transactional`, a resilience library's annotations) should run. No test shows it (G-ADOPT-11).
**Decision:** a test-mode test advises a command handler bean with a `MethodInterceptor` through `ProxyFactory` (class
proxy, as Spring Boot creates by default; no AspectJ dependency) and counts one advice call per handling, for an
immediate and an outbox command. An interface (JDK) proxy is covered too: it must either run the advice or fail at
startup with a message naming the bean; the outcome is recorded in G-ADOPT-11. Resilience4j's own adapter stays in 022.

## R11 — Starter changes (additive)

- **`SagaRuntimeCustomizer`** (public, `@FunctionalInterface`, `void customize(SagaRuntime.Builder builder)`), applied
  to the builder in `@Order` after the starter's own settings. Spring Boot's `RestClientCustomizer`,
  `Jackson2ObjectMapperBuilderCustomizer` and the starter's own `EventReceiverCustomizer` use the same idiom, so it is
  well known. Applications gain it as well (for example a custom `sagaIds` supplier), and the starter README documents
  it.
- **Nothing else changes in the starter.** The `sagaforge` endpoint stays transport-bound. In test mode it is absent,
  and the `sagas` endpoint (015) works. The spec is amended: FR-016 names the startup log line, and US2 scenario 3 uses
  the `sagas` endpoint.

## R12 — Conflicting application beans (FR-011)

**Decision.**
- The test auto-configuration's storage, context-store, dispatcher and outbox beans are unconditional.
- A `SmartInitializingSingleton` (`TestModeBeanCheck`) verifies that each of `StorageProvider`, `SagaContextStore`,
  `EventDispatcher`, `Outbox` and `MessageStore` has only the test mode's bean, or none for `MessageStore`. Otherwise it
  throws the starter's `SagaForgeConfigurationException`, naming the application's bean and saying that the test mode
  supplies it. The starter's `SagaForgeConfigurationFailureAnalyzer` prints it.
- `EventReceiverCustomizer` beans are allowed.

## R13 — The Spring example's own persistence

**Facts.**
- The example's `OrderRepository` is a Spring Data JDBC `CrudRepository`.
- `SpringDataAggregateResolver` finds repositories through Spring Data's `Repositories`, so a hand-written bean would
  not be found.
- `OrderPlacement.place` is `@Transactional`.

**Decision.**
- The example's context test makes `OrderRepository` a Spring Data **map repository** (`spring-data-keyvalue`'s
  `@EnableMapRepositories` in a test configuration, test scope, version managed by the Spring Data BOM).
- It excludes the JDBC auto-configurations (`DataSourceAutoConfiguration`, the JDBC repositories, SQL initialisation)
  through the test's own arguments, and starts with `WebApplicationType.NONE`.

So the real `SpringDataAggregateResolver` loads and saves `Order` with no database (D3: the application brings its own
repository double). Map repositories are not transactional, so their writes stay on rollback (G-020-02).

**Alternatives.**
- A hand-written `OrderRepository` plus an `AggregateResolver` bean. Rejected: it bypasses the resolver wiring that the
  test is meant to cover.
- An embedded H2 database. Rejected: the acceptance test must use no database at all.

## R14 — JUnit and the Spring test framework in this repository

**Facts.** The repository is on JUnit 5 (jqwik 1.9), and Spring Framework 7's `SpringExtension` needs JUnit 6
(G-008-04).

**Decision.**
- The module's own tests exercise the annotation path through Spring's framework-neutral `TestContextManager`: they
  build it for an annotated test class and call `beforeTestClass`, `prepareTestInstance` and `beforeTestMethod` by
  hand. This covers the `ContextCustomizerFactory` and the reset `TestExecutionListener` without `SpringExtension`.
- Acceptance tests in the examples use the programmatic switch with `SpringApplicationBuilder`.
- The guide shows the annotation with `@SpringBootTest`, which is how applications use it. Its snippet is copied from
  a compiling test class whose `@SpringBootTest` run is skipped here (G-020-06).

## R15 — Reset between test methods (FR-020)

**Decision.**
- `SagaStateResetTestExecutionListener` (`TestExecutionListener`, registered in `spring.factories`) calls
  `InMemorySagaInfrastructure.reset()` in `beforeTestMethod` when the context contains the marker.
- `reset()` clears storage, history, context values, scheduled messages, the loop-back queue, recorded commands and
  outcomes, and the id counters, and sets the clock back to its start.
- `SagaFixture.reset()` is the on-demand form.
- With the programmatic switch, the test calls reset itself, for example in `@BeforeEach`.

## Implementation notes (2026-11-30)

- **R13 deviation**: the Spring example's map repository is declared through `KeyValueRepositoryFactoryBean`, not
  `@EnableMapRepositories`. With Spring Data JDBC on the class path, strict repository mode leaves a `@Table` entity to
  JDBC, and Saga Forge's `SpringDataAggregateResolver` needs a repository factory bean that Spring Data's
  `Repositories` lists. Keyvalue leaves `@Version` null, so the template turns its insert into an update. The jMolecules
  example's repository is plain JDBC; its context test replaces it with an in-memory subclass (memory.md G-020-11).
- **Ordering**: `SagaForgeTestAutoConfiguration` runs before Boot's `TransactionAutoConfiguration`, so
  `@EnableTransactionManagement`'s condition sees the in-memory transaction manager.
- **FR-018**: `SagaFixture.instance(...)` now fails on more than one match instead of returning the most recent; the
  frozen clock tied `createdAt` (memory.md G-020-12).
