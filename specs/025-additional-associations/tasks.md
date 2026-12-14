# Tasks: Additional Saga Associations

**Input**: design documents in `specs/025-additional-associations/` (spec, plan, research, data-model,
contracts/saga-context-associations.md, quickstart)

**Tests**: requested. The contract names a test for every rule (C1 to C12), and the repo's rule is to test an
abstraction before relying on it. Write each test first and see it fail.

Paths: `core` = `saga-forge-core/src/main/java/io/github/gkosharovdev/sagaforge/core`, `rt` =
`saga-forge-runtime/src/main/java/io/github/gkosharovdev/sagaforge/runtime/internal`, `rtt` =
`saga-forge-runtime/src/test/java/io/github/gkosharovdev/sagaforge/runtime`, `fx` =
`saga-forge-test/src/main/java/io/github/gkosharovdev/sagaforge/test`, `fxt` =
`saga-forge-test/src/test/java/io/github/gkosharovdev/sagaforge/test`.

## Phase 1: Setup

- [X] T001 Merge PR 74 (`fix/stored-name-lookups`) into master and rebase `025-additional-associations` on it, so 0.10.0 carries the 0.9.1 fixes; confirm `mvn -q verify -pl saga-forge-core,saga-forge-runtime,saga-forge-test -am` is green before any change

## Phase 2: Foundational (blocks every story)

- [X] T002 Add abstract `void associateWith(String property, String value)` to `core/lifecycle/SagaContext.java` with the Javadoc in contracts/saga-context-associations.md, and a class-Javadoc paragraph saying associations follow the unit of work while business values do not
- [X] T003 [P] Add `SagaInstance withAssociations(Map<String, String>)` to `core/spi/SagaInstance.java` (validated like the constructor; unmodifiable copy) with a case in `saga-forge-core/src/test/java/io/github/gkosharovdev/sagaforge/core/spi/SagaInstanceTest.java`
- [X] T004 [P] Implement `associateWith` in the core test doubles `saga-forge-core/src/test/java/io/github/gkosharovdev/sagaforge/core/lifecycle/fixtures/InMemorySagaContext.java` and `.../core/execution/harness/HarnessSagaContext.java` with the one-value rule (C1, C2, C3)
- [X] T005 Write `rtt/internal/EngineSagaLifecycleAssociationsTest.java` (fails first): `associate` adds to the working copy and `addedAssociations`; same value no-op; other value `IllegalStateException` naming saga type, instance, property, both values; `associations()` is live; `keepAssociations` adds absent properties, skips equal ones and reports a differing one
- [X] T006 Implement `associate`, `associations`, `addedAssociations`, `keepAssociations` in `rt/EngineSagaLifecycle.java` per data-model.md, using `SagaInstance.withAssociations`
- [X] T007 [P] Add `associationAdded(Correlation, String step, String property, String value)` (DEBUG `saga.association.added`) and `associationNotKept(...)` (INFO `saga.association.notKept`) to `rt/Diagnostics.java`
- [X] T008 Give `rt/EngineSagaContext.java` a lifecycle collaborator chosen at construction: `associateWith` validates arguments (`IllegalArgumentException`), delegates to `lifecycle.associate` and logs `associationAdded`; a refusing context (no lifecycle) throws `IllegalStateException`. Cover it in `rtt/internal/EngineSagaContextTest.java` (C3)
- [X] T009 In `rt/WorkContext.java` keep `newSagaObject()` for steps (associating context) and add `newCompensatingSagaObject()` (refusing context); switch `rt/RunCompensation.java` to the latter

**Checkpoint**: core and runtime compile; existing tests stay green.

## Phase 3: User Story 1 - A step associates its instance with a second business key (P1) 🎯 MVP

**Goal**: a step's `associateWith` routes later events on that property.
**Independent test**: `AssociateWithTest` and `AssociationRoutingTest` pass over the runtime's in-memory doubles.

- [X] T010 [P] [US1] Add a test saga model `rtt/fixtures/associations/` (`ReopenSaga`, `ReopenFixture`, `ReopenScript`; quickstart's `ReopenSaga`: start on `bookingId` associating `changeRequestId`; `ReopenDone` `@EndSaga` on `changeRequestId`; `ReopenRejected` `@StartCompensation` on `changeRequestId`; `ClaimReleased` on `bookingId`; one compensation for the start step; events with `@AggregateIdentifier`)
- [X] T011 [US1] Write `rtt/AssociateWithTest.java` (fails first): C1 no-op, C2 refusal fails the step, C4 a compensation calling `associateWith` fails with `IllegalStateException`, C5 committed with the step and gone after a transient failure that is retried (the retry adds it again)
- [X] T012 [US1] Write `rtt/AssociationRoutingTest.java` (fails first): C7 `ReopenDone(b-1, r-1)` continues the instance, a claim event on `b-1` continues it, an event on a property the instance lacks is `UNMATCHED`; C8 an event recorded by the start step and taken by a `changeRequestId` step continues the instance in the same unit of work; C9 `SagaCompleted.associations()` holds both; C10 `operations().findByAssociation("changeRequestId", "r-1")` finds it
- [X] T013 [US1] In `rt/RunSteps.java` make `correlates` read `context.lifecycle().associations()` instead of the associations remembered at the locked read (research R4); keep `rememberCommitted` for commands and steps
- [X] T014 [US1] Run `UnitOfWorkBoundaryTest` and the runtime suite; fix any write outside `UnitOfWork`

## Phase 4: User Story 2 - A stale event leaves the current instance alone (P1)

**Goal**: booking-service's acceptance scenario.
**Independent test**: the stale-event cases in `AssociationRoutingTest`.

- [X] T015 [US2] Add to `rtt/AssociationRoutingTest.java`: request A's instance ended (completed, and in a second case compensated), request B's running for the same `bookingId`; `ReopenRejected(b-1, A)` gives `DUPLICATE` or `UNEXPECTED` for A only and leaves B `RUNNING` with no compensation; with no A instance at all, `UNMATCHED`

## Phase 5: User Story 3 - A failure translator names the business request (P1)

**Goal**: FR-005, the failed attempt's associations reach `SagaFailed`/`SagaCompensated`.
**Independent test**: `AssociationFailureTest`.

- [X] T016 [US3] Write `rtt/AssociationFailureTest.java` (fails first): C6 the start step associates then throws a `FinalFailure` → `FAILED`, stored with both associations, `SagaFailed` carries both; an unclassified failure the same; a later step associates then fails finally after an earlier commit → compensation starts, the instance keeps the association, `SagaCompensated` carries it; a conflicted unit of work (`NOT_HANDLED`) keeps nothing; retry exhausted on redelivery keeps nothing new
- [X] T017 [US3] Add `Map<String, String> addedAssociations` to `RunSteps.Failed` in `rt/RunSteps.java`, filled from `context.lifecycle().addedAssociations()` when the unit of work fails
- [X] T018 [US3] Pass `failed.addedAssociations()` through `rt/AttemptLoop.java` (`failedWrite`, `finalOrFailed`) to `RecordFailure.record` and `StartCompensation.record`; pass `Map.of()` on the exhausted-on-redelivery path
- [X] T019 [US3] Add the `keep` parameter to `rt/RecordFailure.java` and `rt/StartCompensation.java`; in `perform`, call `lifecycle.keepAssociations(keep)` before `fail` / `startCompensation` (StartCompensation's own fallback to `RecordFailure` passes it on)

## Phase 6: User Story 4 - Testing with the fixture (P2)

**Goal**: `SagaFixture` and Spring test mode behave as the runtime; `expectAssociation`.
**Independent test**: `AssociationsFixtureTest`.

- [X] T020 [P] [US4] Write `fxt/AssociationsFixtureTest.java` (fails first) with a fixture copy of the reopen model under `fxt/fixtures/`: quickstart checks 1 to 4, `expectAssociation` pass and failure text, `fixture.instance(ReopenSaga.class, "r-1")`, the fixture's `SagaFailed` carrying `changeRequestId`
- [X] T021 [US4] Add `Then expectAssociation(String property, String value)` to `fx/Then.java` (failure: `expected association: p=v` / `associations: {…}` sorted)
- [X] T022 [P] [US4] Add an associations case to `fxt/FixtureParityTest.java` comparing the fixture with a hand-assembled runtime
- [X] T023 [P] [US4] Add a context test with an associating saga to `saga-forge-spring-boot-test/src/test/java/io/github/gkosharovdev/sagaforge/spring/test/` (no production change)

## Phase 7: User Story 5 - Upgrading with running instances (P2)

**Goal**: Postgres round-trips several associations; a one-association instance continues.
**Independent test**: `AssociationsPostgresContainerTest` with `-Pcontainer-tests`.

- [X] T024 [US5] Write `saga-forge-storage-postgres/src/test/java/io/github/gkosharovdev/sagaforge/storage/postgres/AssociationsPostgresContainerTest.java` (`@Tag("container")`): save and read back two associations, `findByAssociation` by each, a save that adds one keeps both rows; an instance inserted with one association (as 0.9.x wrote it) is continued by a runtime over Postgres and adds a second (C11)
- [X] T025 [P] [US5] Assert in an existing `sagas` endpoint test of `saga-forge-spring-boot-starter` that `associations` lists an added association

## Phase 8: Polish & Cross-Cutting

- [X] T026 [P] `.kiro/specs/saga-forge-framework/design.md`: Property 56 (association routing and outcome associations) and the `associateWith` contract in its note on the context document; `.kiro/specs/saga-context-lifecycle/design.md` stays unchanged, as the note and AGENTS.md keep it as a historical record
- [X] T027 [P] Guide: `docs/guide/model-reference.md` (associations, one-value rule, unit-of-work rule), `recipes.md` (a second business key, snippet from `AssociationsFixtureTest`'s model), `testing.md` (`expectAssociation`), `operations.md` (outcome `associations()`), `renaming.md` (association property names are stored names), `limitations.md` (G-025-01 to G-025-03); then `docs/agents/saga-forge/SKILL.md`, `docs/agents/AGENTS-snippet.md` and `bash docs/guide/build-llms-full.sh`
- [X] T028 [P] `docs/use-cases.md`: the reopen story with the stale-event case
- [X] T029 `.specify/memory/memory.md`: G-025-01 to G-025-04; close G-ADOPT-07 and G-ADOPT-22 (target 0.10.0); AGENTS.md "Current Status" entry for 025
- [X] T030 `mvn spotless:apply`, then the whole build `mvn -Pcontainer-tests verify` and the release build `mvn -P release -Dgpg.skip -DskipTests install`; record the test counts in AGENTS.md
- [ ] T031 Tell booking-service the snapshot is on master (quickstart "Adopter check")

## Dependencies

- Setup (T001) → Foundational (T002 to T009) → stories.
- US1 (T010 to T014) is the MVP and first: US2 and US3 reuse its model (T010) and routing change (T013).
- US2 (T015) needs only US1.
- US3 (T016 to T019) needs Foundational and T010; independent of US2.
- US4 (T020 to T023) needs US1 and US3 for the full checks; T021 can start after Foundational.
- US5 (T024, T025) needs Foundational only.
- Polish after the stories it documents; T030 last but one, T031 last.

## Parallel Examples

- Foundational: T003, T004, T007 together; then T005 → T006 → T008 → T009.
- After US1: US2 (T015), US3 (T016 to T019) and US5 (T024, T025) in parallel; they touch different files except
  `AssociationRoutingTest` (US2 only) and `RunSteps.java` (T013 before T017).
- Polish: T026, T027, T028 together.

## Implementation Strategy

1. MVP: Setup + Foundational + US1, so a step can associate and route. Demo with `AssociationRoutingTest`.
2. Add US2 and US3 together: the two P1 adopter needs (stale events, failure translator).
3. US4 makes it usable for booking-service's fixture tests; US5 proves Postgres and the upgrade.
4. Polish, the whole build, then hand the snapshot to booking-service before tagging 0.10.0.
