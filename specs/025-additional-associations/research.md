# Research: Additional Saga Associations (025)

Checked on `025-additional-associations` (from master e6ca99c, 0.10.0-SNAPSHOT).

## R1: Where the API lives

- **Decision**: `SagaContext.associateWith(String property, String value)`, an abstract interface method.
- **Rationale**: the saga already holds one `SagaContext` field (Property 9), and booking-service proposed it. The
  closest well-known counterpart is Axon's `SagaLifecycle.associateWith(key, value)`: same name, same meaning.
- **Not a default method**: a default that throws `UnsupportedOperationException` would break substitutability (LSP).
  The only implementations are the engine's `EngineSagaContext` and two core test doubles (`InMemorySagaContext`,
  `HarnessSagaContext`), which all implement it. `SagaContext` is engine-provided, never implemented by applications;
  the 0.10.0 notes mention the new abstract method.
- **Alternatives**: a separate injected `SagaAssociations` field (a second recognised field type, a new scanner rule,
  for one method); `SagaLifecycle` (the engine-facing contract, never injected into sagas); a static annotation
  attribute such as `@SagaStep(associate = {"changeRequestId"})` (deferred: it cannot add a value that is not an event
  property, and booking-service needs the imperative form).

## R2: Associations follow the unit of work, unlike context values

- **Decision**: `associateWith` changes the instance's working copy in `EngineSagaLifecycle`; it is written by the unit
  of work's `StorageProvider.save` and rolled back with it. `SagaContext` Javadoc states the difference: business values
  are write-through and survive a rollback, associations do not.
- **Rationale**: associations decide routing, so they must commit atomically with the step that made them true. A
  write-through association would route events to an instance whose step rolled back.
- **Alternative**: write-through via `SagaContextStore` (rejected: routing state outside the transaction, and the
  context store cannot write `saga_association`).

## R3: Keeping a failed attempt's associations (FR-005)

- **Decision**: `EngineSagaLifecycle` records the associations added during the unit of work (`addedAssociations()`).
  `RunSteps.Failed` carries them. `AttemptLoop` passes them to `RecordFailure.record` and `StartCompensation.record`,
  whose works apply them to the re-read instance (`EngineSagaLifecycle.keepAssociations`) before `fail` /
  `startCompensation`. A kept property that the stored instance already has with another value is skipped and logged
  (`saga.association.notKept`): only possible if another process moved the instance on (G-ENG-10).
- **Rationale**: the status write is the only write after a rollback; it already re-reads the instance under its lock.
  Keeping the associations there needs no new unit of work and no new write.
- **Not kept**: `Conflicted` (`NOT_HANDLED`) and interrupted attempts (nothing is written); the retry-exhausted write on
  redelivery (no attempt ran, `RunSteps.Resume`); a retried attempt's rollback (the retry adds them again).
- **Safe**: a `FAILED` instance only turns later events into `UNEXPECTED`/`DUPLICATE`; a `COMPENSATING` instance resumes
  compensation on any correlated event, as it already does for its start association.

## R4: In-process events in the same unit of work

- **Decision**: `RunSteps.correlates` reads the lifecycle's live working copy, not the associations remembered at the
  locked read.
- **Rationale**: an event recorded by the start step and taken by a later step of the same instance on the just-added
  property must continue that instance in the same unit of work, as it would after a commit.

## R5: Compensations cannot add associations

- **Decision**: `WorkContext.newSagaObject()` (steps) gives the saga an `EngineSagaContext` that can associate;
  `WorkContext.newCompensatingSagaObject()` (compensations) gives one that refuses with `IllegalStateException`. The
  choice is made by the caller (`RunSteps`, `RunCompensation`), never by a flag set later.
- **Rationale**: an association added while compensating routes nothing useful and would differ between the first run
  and a resumed one. Constructor-time choice avoids temporal coupling.

## R6: Storage

- **Decision**: no change. `PostgresStorageProvider.save` deletes and re-inserts all `saga_association` rows of the
  instance; the primary key `(saga_id, association_property)` enforces one value per property; `findByAssociation` is
  by property and value. `FixtureStorage` and `TransactionalInMemoryStorageProvider` already filter by property and
  value. Container test added for several associations and for an instance saved with one association before the
  upgrade (FR-009, FR-010).
- **Concurrency**: the instance row lock (`findByIdAndLock`) already serialises writers; the association rows are
  rewritten under it.

## R7: No history entry (FR-013, decided 2026-12-14)

No new `SagaLifecycleEventKind`. Associations are visible on the instance (`sagas` endpoint, `SagaOperations`,
`InstanceView`); the `STEP_COMPLETED` entry names the step.

## R8: Fixture

- `Then.expectAssociation(property, value)` checks the subject instance's associations; the failure text lists them.
- `SagaFixture.instance(Class, value)` already matches any association value (`containsValue`), so it finds an instance
  by an added value; an ambiguous lookup keeps failing as before (G-020-12).
- Spring test mode runs the same runtime and fixture, so nothing specific is needed; `OrderApplicationContextTest`-style
  coverage through one test in `saga-forge-spring-boot-test`.

## R9: Diagnostics

- DEBUG `saga.association.added sagaType= sagaId= uow= step= property= value=` (no history entry, so the log is where an
  operator sees the moment). Values are business keys, already logged as association values today.
- INFO `saga.association.notKept` (R3).
- No new span attribute or metric.
