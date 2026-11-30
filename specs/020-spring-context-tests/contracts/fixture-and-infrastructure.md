# Contract: `InMemorySagaInfrastructure` and the `SagaFixture` additions

**Module**: `saga-forge-test` | **Package**: `io.github.gkosharovdev.sagaforge.test` | **Spec**: FR-017 to FR-020, D4,
D8, SC-007

`saga-forge-test` still depends only on `saga-forge-core` and `saga-forge-runtime`.

## `InMemorySagaInfrastructure`

This class is for integrations that assemble a runtime themselves, such as the Spring test mode. Tests use
`SagaFixture`.

```java
public final class InMemorySagaInfrastructure {
  public static Builder builder();

  public StorageProvider storage();
  public SagaContextStore contextStore();
  public EventDispatcher dispatcher();
  public Outbox outbox();                       // IN_TRANSACTION, supportsCommands, supportsScheduling
  public FixtureClock clock();

  public void customize(SagaRuntime.Builder runtime);   // hooks only, see below
  public Snapshot snapshot();                   // everything, context values included
  public Snapshot unitOfWorkSnapshot();         // everything but context values (added in implement)
  public boolean isDelivering();                // added in implement
  public void deliverPending(EventReceiver events, CommandReceiver commands);
  public void deliverDue(EventReceiver events, CommandReceiver commands);
  public SagaFixture fixture(SagaRuntime startedRuntime);
  public SagaFixture fixture(SagaRuntime startedRuntime, EventReceiver events); // added in implement
  public void reset();

  public interface Snapshot { void restore(); }

  public static final class Builder {
    public Builder startingAt(Instant start);
    public Builder checkContextValues(boolean check);
    public Builder outboxCommandAttempts(int attempts);       // >= 1, default 1; the test mode passes
                                                              // saga-forge.transport.max-attempts (FR-012)
    public Builder metadataAccessor(MetadataAccessor accessor);
    public Builder maxDeliveries(int maximum);                // >= 1, default 10_000
    public Builder aggregates(Set<Class<?>> aggregateTypes, DomainTypes domainTypes); // fixture only
    public InMemorySagaInfrastructure build();
  }
}
```

`customize` sets `commandInterceptor`, `retryPause(clock::advance)`, `logger`, `sagaIds` (`saga-N`), `unitOfWorkIds`
(`uow-N`) and `recovery(withEnabled(false))` on the given builder. It sets no storage, transaction or delivery plug-in.

| Call | Precondition | Failure |
|---|---|---|
| `fixture(runtime)` | `runtime.isStarted()`, first call | `IllegalStateException` |
| `deliverPending` / `deliverDue` | not called re-entrantly on a thread that is already delivering | a re-entrant call returns at once (the outer loop drains) |
| more than `maxDeliveries` messages in one drain | | `IllegalStateException` naming the bound and the last message type |
| `Snapshot.restore()` twice | | `IllegalStateException` |

## `SagaFixture` additions

```java
public Then whenInvoking(Runnable action);
public void reset();
```

`Then` gains two expectations (FR-017a, amended 2026-11-30, SF-20). They apply to a built fixture and to the attached
one, and cover every outbox command the delivery gave up, saga-scoped or not:

```java
public Then expectNoCommandSetAside();
public Then expectCommandSetAside(Class<?> commandType, FailureClassification classification); // FINAL or EXHAUSTED
```

The loop-back records a give-up in a package-private record (command type, `CommandId`, classification, cause type,
attempts) next to the existing report to `CommandReceiver.receiveFailure`, which stays saga-scoped only. No new public
type: core's `CommandFailure` refuses a command id that is not saga-scoped, and the expectations are the only way in.
A failure message names the command type, its classification, the cause type and the attempts.

- `whenInvoking` runs `action` on the calling thread. Every delivery that the action causes during the call counts
  towards the returned `Then`, including deliveries triggered from commit callbacks on that thread. If `action` throws,
  the exception propagates and nothing is recorded.
- In a fixture created by `InMemorySagaInfrastructure.fixture(...)`, five members throw `IllegalStateException`:
  `givenAggregates`, `aggregate`, a `Builder.failCommand` rule (not reachable, since there is no builder) and the
  record-and-answer mode. The message names the Spring alternative, for example "replace the handler bean with a test
  double". Every other member behaves as in a built fixture: `given`, `when`, `whenTimeElapses`, `whenTimeReaches`,
  `whenOperator`, `instance`, `operations`, `commands`, `clock`.

## Additions made during implementation (2026-11-30)

- `unitOfWorkSnapshot()`: a rollback of a transaction a unit of work began leaves the context values it wrote, as
  production does (context values live outside the transaction); `snapshot()` covers an application's transaction,
  whose rollback also discards context values (FR-008). The fixture's own transactions use `unitOfWorkSnapshot()`.
- `isDelivering()`: the delivering flag lives in the infrastructure, so `TestTransactionBoundary` reads it and the
  attached fixture's own deliveries (`when`, `whenTimeElapses`) begin `REQUIRES_NEW` like the Spring side's.
- `fixture(runtime, events)`: the attached fixture delivers to the context's decorated `EventReceiver`. With it the
  attached fixture drives `deliverDue` itself, so T031's separate due-delivery hook is not needed.
- Recorded commands are a snapshot participant, so the interceptor no longer depends on the fixture's transactions.

## Compatibility

Existing fixture tests are unchanged. `FixtureParityTest`, `OutboxCommandFailureParityTest`, `FixtureMetadataTest` and
the examples' fixture tests run unmodified against the rewritten `build()`.
