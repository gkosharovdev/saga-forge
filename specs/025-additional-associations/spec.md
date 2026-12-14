# Feature Specification: Additional Saga Associations

**Feature Branch**: `025-additional-associations`

**Created**: 2026-12-14

**Status**: Draft

**Input**: booking-service SF-13 (G-ADOPT-07, raised to P2 on 2026-12-14) and SF-29 (G-ADOPT-22): an instance has exactly
one association, set from its start event, so every event a saga reacts to must carry that value, and an outcome
listener knows only that value. A saga step, the start step included, can add an association with
`SagaContext.associateWith(property, value)`; later steps match on any of the instance's associations; outcome events
carry them all. Target release 0.10.0, together with the fixes of PR 74 (no separate 0.9.1).

## Context

Checked on `master` (e6ca99c, 0.10.0-SNAPSHOT):

| Concern | Today |
|---|---|
| Model | `SagaInstance.associations` is a map, property to value; every instance has exactly one entry, the start step's `associationProperty` and the start event's value. |
| Storage | `saga_association` has primary key `(saga_id, association_property)` and an index on `(association_property, association_value)`; `PostgresStorageProvider.save` deletes and re-inserts an instance's rows on every save. Several properties per instance need no DDL. |
| Routing | A non-start step correlates with `findByAssociation(step.associationProperty, eventValue)`, filtered to the saga type: the property and the value together, no fallback. No instance → `UNMATCHED` (`saga.event.unmatched`); only ended ones → `DUPLICATE` or `UNEXPECTED`. |
| Failure write | After a step's unit of work rolls back, the `FAILED` write (or the start of compensation) is a separate unit of work over the committed instance, so anything the failed attempt changed on the instance is gone. |
| Outcome events | `SagaOutcome.associations()` is the instance's association map at the terminal write. |
| `SagaContext` | Business values live in their own record, outside the unit of work: a value written by a rolled-back step stays readable. |

The booking-service case: a reopen saga starts on `bookingId` (claim events carry nothing else). Booking's own outcome
events for the change request (`BookingReopened`, `BookingReopenRejected`) carry `changeRequestId`. With `bookingId` as
the only association, a late `BookingReopenRejected` for request A can match the instance for a later request B of the
same booking and compensate it; and a `SagaFailed` translator cannot say which request to refuse.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - A step associates its instance with a second business key (Priority: P1)

A saga author calls `associateWith("changeRequestId", event.changeRequestId())` in the start step. Later steps that
declare `associationProperty = "changeRequestId"` are matched by that value, while steps on `bookingId` keep matching by
the start association.

**Why this priority**: it is the whole feature; booking-service relies on publication order until it exists.

**Independent Test**: a fixture test with a two-key saga: the start event associates the second key, an event carrying
only the second key continues the instance.

**Acceptance Scenarios**:

1. **Given** an instance started on `bookingId = b-1` whose start step associated `changeRequestId = r-1`, **When**
   `BookingReopened(b-1, r-1)` arrives for a step on `changeRequestId`, **Then** that instance's step runs.
2. **Given** the same instance, **When** a claim event for `b-1` arrives for a step on `bookingId`, **Then** that
   instance's step runs, as before.
3. **Given** a step that associated a value, **When** the instance is read through `SagaOperations.find`,
   `findByAssociation(property, value)`, the `sagas` endpoint or the fixture's `InstanceView`, **Then** every association
   is listed.

---

### User Story 2 - A stale event for another request does not touch the current instance (Priority: P1)

Booking's acceptance scenario: request A's instance has ended (or never started), request B's instance for the same
booking is running. A late `BookingReopenRejected(b-1, A)` must not compensate B's instance.

**Why this priority**: this is the production risk of SF-13; it starts counting with the first support-driven reopen.

**Independent Test**: a fixture test with two requests on one booking and an out-of-order rejection.

**Acceptance Scenarios**:

1. **Given** B's instance is running with `bookingId = b-1`, `changeRequestId = B`, and no instance has `changeRequestId =
   A`, **When** `BookingReopenRejected(b-1, A)` arrives for a step on `changeRequestId`, **Then** the result is
   `UNMATCHED` and B's instance is unchanged.
2. **Given** A's instance has ended and B's is running, **When** `BookingReopenRejected(b-1, A)` arrives, **Then** the
   result concerns A's ended instance only (`DUPLICATE` or `UNEXPECTED`) and B's instance is unchanged.

---

### User Story 3 - A failure translator names the business request (Priority: P1)

A `SagaFailed` listener reads `changeRequestId` from `associations()` and refuses exactly that request, replacing
booking's "refuse whatever reopen is pending" command.

**Why this priority**: closes SF-29; without it the translator is only correct while one request per booking is pending.

**Independent Test**: a fixture test where the start step associates the key and then fails finally; the fixture's
`SagaFailed` carries both associations.

**Acceptance Scenarios**:

1. **Given** a start step that associates `changeRequestId = r-1` and then fails with a final failure, **When** the
   failure is recorded, **Then** the instance is `FAILED`, it is stored with both associations, and its `SagaFailed`
   carries both.
2. **Given** a later step that associates a key and then fails finally after an earlier unit of work committed, **When**
   compensation starts, **Then** the instance keeps the new association and its `SagaCompensated` (or `SagaFailed` with
   phase `COMPENSATION`) carries it.
3. **Given** an instance that completes, **When** `SagaCompleted` is recorded, **Then** it carries every association.

---

### User Story 4 - Testing additional associations with the fixture (Priority: P2)

A test author uses `SagaFixture` as for any saga: associations added in a step are visible to later `given`/`when`
events, to `InstanceView`, to a new `Then.expectAssociation(property, value)` and to the outcome events the fixture
collects. Spring test mode behaves the same.

**Why this priority**: booking-service adopts through fixture tests first; it is useful only with US1.

**Independent Test**: the fixture tests of US1 to US3, plus fixture parity with a hand-assembled runtime.

**Acceptance Scenarios**:

1. **Given** a fixture whose start step associated `changeRequestId = r-1`, **When** the test calls
   `expectAssociation("changeRequestId", "r-1")`, **Then** it passes; with another value it fails, naming the instance's
   associations.
2. **Given** the same fixture, **When** `fixture.instance(Saga.class, "r-1")` is called, **Then** it returns the
   instance.

---

### User Story 5 - Upgrading with running instances (Priority: P2)

An application with instances started under 0.9.x upgrades to 0.10.0. Those instances continue with the single
association they have; nothing is backfilled.

**Why this priority**: other adopters will upgrade with running instances.

**Independent Test**: a Postgres container test that saves a one-association instance and continues it with the new
runtime.

**Acceptance Scenarios**:

1. **Given** an instance stored with one association, **When** an event on its start property arrives under 0.10.0,
   **Then** it continues and a step may add an association then.
2. **Given** an instance stored with one association, **When** an event arrives for a step on a property the instance
   never received, **Then** the result is `UNMATCHED`, as for any unknown value.

### Edge Cases

- **Same property, same value**: a no-op, also for the start property.
- **Same property, different value**: refused with `IllegalStateException` naming the property, both values and the
  instance; inside a step this fails the step like any exception from step code (unclassified unless a classifier says
  otherwise).
- **Blank property or value, or `null`**: `IllegalArgumentException`.
- **Outside a step's unit of work** (a compensation, a listener, no unit of work): `IllegalStateException`. Compensations
  cannot add associations.
- **A retried attempt**: the rolled-back attempt's associations are gone; the retry adds them again (a no-op if equal).
- **A conflicted unit of work** (`NOT_HANDLED`): nothing is written, associations included.
- **Two active instances of one saga type with the same added association**: allowed, as two instances sharing a start
  association value are today for non-start steps; an event on that value continues each of them.
- **An abandoned start** (crash before the start unit of work commits): only the start association exists, so the
  recovery sweep's `SagaFailed` under `AbandonedStartPolicy.FAIL` carries only that one.
- **A deadline timeout step** (`@DeadlineExpired`, no `associationProperty`): may add associations like any step.
- **The duplicate-start check** stays per (saga type, start property, start value); added associations do not take part.

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: `SagaContext` MUST offer `associateWith(String property, String value)`, callable from a `@SagaStep`
  method (start, ordinary, `@StartCompensation`, `@EndSaga` or deadline timeout step) during its unit of work.
- **FR-002**: An instance MUST hold at most one value per property. Associating an existing property with its current
  value MUST be a no-op; with a different value MUST throw `IllegalStateException`. Associations MUST NOT be removable.
- **FR-003**: `associateWith` MUST reject a `null` or blank property or value with `IllegalArgumentException`, and a call
  outside a step's unit of work (including compensations) with `IllegalStateException`.
- **FR-004**: An association added by a step MUST be written with the instance in that step's unit of work, and MUST be
  discarded when that unit of work rolls back, except as FR-005 says.
- **FR-005**: When a unit of work fails and the runtime records the failure in a separate write (the `FAILED` write, or
  the write that starts compensation), that write MUST keep the associations the failed attempt added before failing.
  A conflicted or interrupted unit of work (`NOT_HANDLED`) MUST NOT keep them.
- **FR-006**: A non-start step MUST correlate an event only through its own `associationProperty` and the event's value
  for it, over all of an instance's associations, with no fallback to another property. Results (`UNMATCHED`,
  `UNEXPECTED`, `DUPLICATE`, `WAITING`, ...) are unchanged in meaning.
- **FR-007**: `SagaOutcome.associations()` (`SagaCompleted`, `SagaFailed`, `SagaCompensated`) MUST carry every
  association of the instance at the terminal write, including those kept by FR-005.
- **FR-008**: `SagaOperations.find`/`findByAssociation`/`list`, the `sagas` endpoint and `InstanceView` MUST show every
  association; `findByAssociation(property, value)` MUST find an instance by an added association.
- **FR-009**: Postgres storage MUST persist and read back several associations per instance with no schema change;
  association property names are stored as written.
- **FR-010**: Instances stored before the upgrade MUST continue unchanged with their existing association; nothing is
  backfilled.
- **FR-011**: `SagaFixture` (builder and Spring test mode) MUST behave as the runtime for FR-001 to FR-008, and MUST
  offer `Then.expectAssociation(String property, String value)`.
- **FR-012**: The in-memory test doubles and the fixture's storage MUST correlate by property and value, as Postgres does.
- **FR-013**: Adding an association MUST NOT write a lifecycle history entry of its own: no new
  `SagaLifecycleEventKind`. The instance's associations show what was added, and the step's `STEP_COMPLETED` entry shows
  which step ran (decided 2026-12-14).
- **FR-014**: The user guide MUST document `associateWith`, the one-value rule, the failure rule (FR-005), the abandoned
  start limit, and that association property names are stored names (`renaming.md`); `docs/agents` and `llms-full.txt`
  MUST follow.

### Key Entities

- **Association**: a (property, value) pair on a saga instance; the start association comes from the start event, added
  ones from steps. One value per property; never removed; ends with the instance.
- **Saga instance**: gains no field; its existing association map holds more than one entry.
- **Outcome event**: unchanged in shape; its `associations()` holds every entry.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: booking-service's reopen saga, associated with `changeRequestId` in its start step, passes its stale-event
  fixture test (a rejection for request A leaves request B's instance unchanged) and its Postgres integration test of
  the reopen flow on a 0.10.0 snapshot.
- **SC-002**: booking-service removes `FailPendingReopen` because every `SagaFailed` of the reopen saga that follows a
  step failure names the change request.
- **SC-003**: An application that never calls `associateWith` behaves exactly as on 0.9.0: same stored rows, same
  results, same outcome events; the whole build including container suites passes unchanged apart from new tests.
- **SC-004**: No schema migration ships with this feature.

## Assumptions

- The API lives on `SagaContext`, as booking-service proposed and the saga already holds one. Unlike its business
  values, which live outside the unit of work, associations follow the unit of work (FR-004, FR-005), because they decide
  routing. Its Javadoc says so.
- No scanner rule ties a step's `associationProperty` to the associations some step adds: they are runtime values. A
  step on a property no instance ever receives sees `UNMATCHED`.
- No uniqueness of an added value across instances (see Edge Cases): it cannot be enforced across processes without a
  schema change, and today's correlation already handles several matching instances.
- A static form (an annotation attribute naming event properties to associate) is out of scope; it can follow if
  adopters ask.
- Outcome events still carry no context values (011 D6); associations are not context values.
- Release: 0.10.0 together with PR 74's fixes; no 0.9.1.
- booking-service builds a snapshot from master and reports back before the tag.
