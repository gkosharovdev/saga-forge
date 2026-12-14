# Quickstart: validating additional associations (025)

## The scenario (booking-service's reopen saga, reduced)

A `ReopenSaga` starts on `ReopenRequested(bookingId, changeRequestId)` with `associationProperty = "bookingId"` and calls
`context.associateWith("changeRequestId", event.changeRequestId())`. `ReopenRejected(bookingId, changeRequestId)` is a
`@StartCompensation` step on `changeRequestId`; `ReopenDone` (`@EndSaga`) is on `changeRequestId`; `ClaimReleased`
is on `bookingId`.

## Checks

1. **Stale event** (`AssociationsFixtureTest`): start request A on `b-1`, end it; start request B on `b-1`; deliver
   `ReopenRejected(b-1, A)`. Expect `DUPLICATE` or `UNEXPECTED` for A's instance, and B's instance unchanged
   (`expectStatus(RUNNING)`, no compensation). With no instance for A at all: `UNMATCHED`.
2. **Second key routes**: deliver `ReopenDone(b-1, B)`; expect B's instance `COMPLETED`, `SagaCompleted.associations()`
   = `{bookingId=b-1, changeRequestId=B}`.
3. **Failed start keeps the key**: make the start step throw a `FinalFailure` after `associateWith`; expect `FAILED`,
   `expectAssociation("changeRequestId", "A")`, `expectOutcomeEvent(SagaFailed.class, f ->
   f.associations().get("changeRequestId").equals("A"))`.
4. **One value per property**: a second `associateWith("changeRequestId", "other")` fails the step with
   `IllegalStateException`.
5. **Postgres** (`AssociationsPostgresContainerTest`, `-Pcontainer-tests`): the same flow over
   `PostgresStorageProvider`; and an instance inserted with one association (as 0.9.x wrote it) continues and adds one.

## Commands

```bash
mvn -pl saga-forge-runtime,saga-forge-test -am verify
```

```bash
mvn -Pcontainer-tests -pl saga-forge-storage-postgres -am verify
```

Expected: all green; the whole build (`mvn -Pcontainer-tests verify`) shows only new tests added, none changed in
outcome (SC-003).

## Adopter check (SC-001, SC-002)

booking-service builds master (`mvn -P release -Dgpg.skip -DskipTests install`), associates the reopen saga with
`changeRequestId`, steps booking's reopen events on it, reads it from `SagaFailed.associations()`, removes
`FailPendingReopen`, and reports the stale-event fixture test and its Postgres IT.
