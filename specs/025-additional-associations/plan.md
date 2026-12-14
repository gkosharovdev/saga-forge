# Implementation Plan: Additional Saga Associations

**Branch**: `025-additional-associations` | **Date**: 2026-12-14 | **Spec**: [spec.md](spec.md) | **Research**: [research.md](research.md)

**Input**: Feature specification from `specs/025-additional-associations/spec.md`

## Summary

A step adds an association to its instance with `SagaContext.associateWith(property, value)`. The association changes
the lifecycle's working copy, so it commits and rolls back with the step's unit of work, except that the status write
after a failed attempt keeps what the attempt added. Routing is unchanged in shape: a step correlates on its own
property and the event's value, now over every association. Outcome events already carry the instance's association
map. No schema change. Ships in 0.10.0 together with PR 74's fixes.

## Technical Context

**Language/Version**: Java 21 (`maven.compiler.release` 21; CI also on JDK 25)

**Primary Dependencies**: none new. Core stays dependency-free; runtime keeps JDK, core and `opentelemetry-api`.

**Storage**: Postgres (`saga-forge-storage-postgres`), unchanged schema; in-memory doubles in test scope.

**Testing**: JUnit 5, AssertJ, ArchUnit (`UnitOfWorkBoundaryTest`), Testcontainers behind `-Pcontainer-tests`.

**Target Platform**: JVM library; Spring Boot 4.1 starter.

**Project Type**: library (multi-module Maven).

**Performance Goals**: no measurable change. `associateWith` is an in-memory map update; Postgres already rewrites all
association rows on each save.

**Constraints**: every write stays inside `UnitOfWork` (ArchUnit); no new schema version; Spotless
(google-java-format); release build with Javadoc.

**Scale/Scope**: a handful of associations per instance.

## Constitution Check

*GATE: passed before Phase 0; re-checked after Phase 1.*

- **I (zero-dependency core)**: `SagaContext.associateWith` and `SagaInstance.withAssociations` are plain core types.
  Pass.
- **II (annotation-driven, declarative)**: `associateWith` is imperative, called from a step, like
  `CommandGateway.send`. Justified: the value may not be an event property (it can be computed or come from a command
  result), and the well-known counterpart (Axon's `SagaLifecycle.associateWith`) is imperative. The declarative routing
  model (`@SagaStep(associationProperty)`) is unchanged; a static `associate` attribute stays possible later
  (research R1). Pass with justification.
- **III (formal spec)**: `.kiro/specs/saga-context-lifecycle/design.md` gains the `associateWith` contract;
  `.kiro/specs/saga-forge-framework/design.md` gains Property 56 (association routing and outcome associations). No new
  scanner rule (research R1, spec Assumptions). Pass.
- **IV (narrow scope)**: no history kind, no uniqueness across instances, no removal, no static form, no schema change.
  Pass.
- **V (documentation hierarchy)**: guide pages `model-reference.md` (associations), `recipes.md` (a second business key),
  `renaming.md` (association property names are stored names), `testing.md` (`expectAssociation`), `operations.md`
  (outcome associations), `limitations.md` (G-025-01 to G-025-03); `docs/agents/saga-forge/SKILL.md`, `AGENTS-snippet.md`, `llms-full.txt`; `docs/use-cases.md`
  gets the stale-event story; AGENTS.md status line. Pass.
- **Composition over inheritance**: no new hierarchy. `EngineSagaContext` holds the lifecycle reference it needs, chosen
  at construction (research R5). Pass.
- **Abstractions tested first**: no new interface or SPI. The one new interface method has three implementations in
  repo and a test per rule (contract C1 to C12).

## Design

Rated by how recognisable each piece is (AGENTS.md):

| Piece | Recognisability |
|---|---|
| `SagaContext.associateWith(property, value)` | High: Axon's `SagaLifecycle.associateWith`, same words, same meaning |
| `SagaInstance.withAssociations(Map)` | High: the record's existing `with…` copy methods |
| `EngineSagaLifecycle.associate` / `addedAssociations` / `keepAssociations` | Medium: internal; names say what they do |
| `RunSteps.Failed.addedAssociations` | Internal record component |
| `Then.expectAssociation` | High: same shape as the other `expect…` methods |

### Core (`saga-forge-core`)

- `core.lifecycle.SagaContext`: abstract `associateWith` with the contract in
  [contracts/saga-context-associations.md](contracts/saga-context-associations.md); class Javadoc explains that
  associations follow the unit of work, unlike business values.
- `core.spi.SagaInstance`: `withAssociations(Map<String, String>)`.
- Test doubles `InMemorySagaContext`, `HarnessSagaContext`: implement it (harness: record on its instance; in-memory:
  a map with the one-value rule).

### Runtime (`saga-forge-runtime`, all package-private)

- `EngineSagaLifecycle`: `associate`, `associations`, `addedAssociations`, `keepAssociations` ([data-model.md](data-model.md)).
- `EngineSagaContext`: constructor takes the lifecycle (or `null` for a refusing context); `associateWith` validates
  arguments, delegates to `lifecycle.associate`, and logs `saga.association.added`.
- `WorkContext`: `newSagaObject()` for steps (associating context), `newCompensatingSagaObject()` for compensations
  (refusing context). `RunCompensation` switches to the latter.
- `RunSteps`: `correlates` reads `context.lifecycle().associations()` (live, research R4); `Failed` gains
  `addedAssociations` from `context.lifecycle().addedAssociations()`.
- `AttemptLoop.finalOrFailed` / `failedWrite`: pass `failed.addedAssociations()` to `RecordFailure.record` and
  `StartCompensation.record`; the exhausted-on-redelivery path passes `Map.of()`.
- `RecordFailure`, `StartCompensation`: new parameter `Map<String, String> keep`; `perform` calls
  `lifecycle.keepAssociations(keep)` before `fail`/`startCompensation`.
- `Diagnostics`: `associationAdded`, `associationNotKept`.
- No change to `EventRouter.correlatedInstances` (already property and value), `StorageProvider`, the transport or the
  outbox.

### Postgres (`saga-forge-storage-postgres`)

No production change. New container test `AssociationsPostgresContainerTest` (C11).

### Fixture (`saga-forge-test`) and Spring test mode

- `Then.expectAssociation(property, value)`.
- `AssociationsFixtureTest` (quickstart checks 1 to 4); `FixtureParityTest` gains an associations case.
- `saga-forge-spring-boot-test`: one context test with an associating saga (no new production code).

### Starter

No change: the `sagas` endpoint already prints every association. One assertion added to an existing endpoint test.

### Examples

`saga-forge-example`'s `example.checkout` gains no change unless a step needs a second key; `docs/use-cases.md` tells
the reopen story with a snippet from a compiling test (G-DOC rule: snippets come from compiling code).

## Project Structure

### Documentation (this feature)

```text
specs/025-additional-associations/
├── spec.md
├── plan.md
├── research.md
├── data-model.md
├── quickstart.md
├── contracts/saga-context-associations.md
├── checklists/requirements.md
└── tasks.md             # /speckit-tasks
```

### Source Code (repository root)

```text
saga-forge-core/src/main/java/io/github/gkosharovdev/sagaforge/core/
├── lifecycle/SagaContext.java                 # associateWith
└── spi/SagaInstance.java                      # withAssociations
saga-forge-core/src/test/java/.../core/
├── lifecycle/fixtures/InMemorySagaContext.java
└── execution/harness/HarnessSagaContext.java
saga-forge-runtime/src/main/java/.../runtime/internal/
├── EngineSagaContext.java  EngineSagaLifecycle.java  WorkContext.java
├── RunSteps.java  RunCompensation.java  AttemptLoop.java
├── RecordFailure.java  StartCompensation.java  Diagnostics.java
saga-forge-runtime/src/test/java/.../runtime/
├── AssociateWithTest.java  AssociationRoutingTest.java  AssociationFailureTest.java
saga-forge-storage-postgres/src/test/java/.../postgres/AssociationsPostgresContainerTest.java
saga-forge-test/src/main/java/.../test/Then.java
saga-forge-test/src/test/java/.../test/AssociationsFixtureTest.java
docs/guide/*.md  docs/use-cases.md  docs/agents/**  llms-full.txt
.kiro/specs/saga-context-lifecycle/design.md  .kiro/specs/saga-forge-framework/design.md
```

**Structure Decision**: existing modules only; no new module.

## Risks

- **`SagaContext` is a public interface**: the abstract method breaks any outside implementation. None is known; noted
  in the 0.10.0 release notes.
- **FR-005 is a new behaviour of the status writes**: covered by C6 for both writes and for `NOT_HANDLED`.
- **G-ENG-10**: another process may move the instance between rollback and status write; `keepAssociations` never
  overwrites a stored value (logged).

## Gaps to record in memory.md (at implementation)

- G-025-01: no static (annotation) form of an added association.
- G-025-02: an abandoned start keeps only its start association.
- G-025-03: no uniqueness of an added value across instances.
- G-025-04: a Kafka transport needs nothing new (associations are instance state), noted for completeness.

## Complexity Tracking

| Violation | Why needed | Simpler alternative rejected because |
|---|---|---|
| Principle II: an imperative call | the value need not be an event property; matches Axon's well-known API | an annotation attribute covers only event properties, and booking-service's need is from a step |
