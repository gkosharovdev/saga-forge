# Contract: `SagaContext.associateWith` and routing (025)

## API (saga-forge-core, `core.lifecycle.SagaContext`)

```java
/**
 * Associates this saga instance with {@code property} = {@code value}, so later steps whose
 * associationProperty is {@code property} are matched by events carrying {@code value}.
 *
 * Unlike the business values of this context, an association follows the step's unit of work:
 * it is stored when that unit of work commits and discarded when it rolls back, except that the
 * write recording the step's failure keeps it, so the outcome event carries it.
 *
 * @throws IllegalArgumentException if property or value is null or blank
 * @throws IllegalStateException if the instance already has another value for property, or when
 *     called outside a @SagaStep's unit of work (a compensation included)
 */
void associateWith(String property, String value);
```

Abstract; no default (research R1).

## Rules

| # | Rule | Test |
|---|---|---|
| C1 | Same property, same value: no-op (also the start property). | `AssociateWithTest` |
| C2 | Same property, other value: `IllegalStateException`; the step fails like any step exception. | `AssociateWithTest` |
| C3 | Null/blank property or value: `IllegalArgumentException`. | `EngineSagaContextTest` |
| C4 | In a `@SagaCompensation`: `IllegalStateException`. | `AssociateWithTest` |
| C5 | Committed with the step's unit of work; gone after a rollback that is retried. | `AssociateWithTest` |
| C6 | Kept by the `FAILED` write and by the compensation start write after a failed attempt; not after `NOT_HANDLED`. | `AssociationFailureTest` |
| C7 | A non-start step correlates only on its own `associationProperty`; no fallback. | `AssociationRoutingTest` |
| C8 | An in-process event of the same unit of work sees an association added earlier in it. | `AssociationRoutingTest` |
| C9 | `SagaCompleted`/`SagaFailed`/`SagaCompensated.associations()` carry every association. | `AssociationFailureTest`, `AssociationRoutingTest` |
| C10 | `SagaOperations.findByAssociation(property, value)` finds by an added association. | `AssociationRoutingTest` |
| C11 | Postgres round-trips several associations; an instance saved with one continues and can add more. | `AssociationsPostgresContainerTest` |
| C12 | The fixture behaves as the runtime (C1 to C10); parity with a hand-assembled runtime. | `AssociationsFixtureTest`, `FixtureParityTest` |

## Formal spec

`.kiro/specs/saga-context-lifecycle/design.md` gains the `associateWith` contract. `.kiro/specs/saga-forge-framework/
design.md` gains **Property 56 (association routing)**: for every instance, step and event, the step continues the
instance if and only if the instance's associations hold the step's `associationProperty` with the event's value; and
every outcome event carries the instance's full association map at its terminal write.

## Fixture (`saga-forge-test`)

```java
/** The subject instance has {@code property} = {@code value} among its associations. */
public Then expectAssociation(String property, String value)
```

Failure text: `expected association: changeRequestId=r-2` / `associations: {bookingId=b-1, changeRequestId=r-1}`.

## Diagnostics

- DEBUG `saga.association.added sagaType=… sagaId=… uow=… step=… property=… value=…`
- INFO `saga.association.notKept sagaType=… sagaId=… property=… stored=… requested=…`
