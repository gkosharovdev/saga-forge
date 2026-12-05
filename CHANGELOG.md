# Changelog

All notable changes to Saga Forge. Versions follow the `vX.Y.Z` release tags.

## 0.7.0 (unreleased)

### Added

- **Sender-supplied command identity** (`specs/021-sender-command-identity`). `CommandGateway.send(command,
  IdempotencyKey)` and `schedule(command, at, IdempotencyKey)` give the command a key-derived `CommandId`
  (`CommandId.keyed(type, key)`, the same whoever sends it and however often). An outbox or scheduled command with the
  same type and key is stored and handled once while its message is retained: a repeat stores nothing, returns
  normally, logs `saga.command.duplicate` and counts `saga_forge.command.duplicates`. A policy that an at-least-once
  listener runs again no longer stores a second command, and its handler keeps one idempotency path
  (`commandId.value()`). See the new guide page "Commands from policies".
- `CommandGateway.reschedule(ScheduledCommandId, Instant)` moves a waiting scheduled command (keyed or not);
  `ScheduledCommandId.of(type, key)` computes a keyed command's handle for `reschedule` and `cancel`.
- SPI defaults: `Outbox.reschedule`, `MessageStore.appendIfAbsent` and `MessageStore.reschedule`, implemented by the
  in-memory transport, `PostgresMessageStore` (no schema change: the primary key deduplicates) and, for keyed sends,
  the Spring Modulith interop store (which still refuses due times, so no reschedule). The test fixture and the Spring
  context test mode keep a key used until `reset()`.
- Telemetry: span attribute `saga_forge.command.keyed`.

## 0.6.1

### Changed

- **A set-aside message no longer makes the `sagaforge` health contributor `DOWN`.** It reports the custom status
  `ATTENTION` with the `setAside` detail (`DEGRADED`, no active relay, takes precedence). Spring Boot leaves statuses
  that are not in `management.endpoint.health.status.order` out of the overall `/actuator/health`, so one poisoned
  message no longer fails liveness checks or deploy gates; alert on the `saga_forge.message_store.messages` gauge. To
  keep the old effect, set `management.endpoint.health.status.order=down,out-of-service,attention,degraded,up,unknown`
  and `management.endpoint.health.status.http-mapping.attention=503` (issue #35).

### Fixed

- **Model collection no longer fails on a library bean with an unresolvable signature.** A bean type outside the
  scanned packages whose methods name a class missing from the class path (`LinkageError`, `TypeNotPresentException`)
  is skipped and logged at DEBUG (`saga.model.bean.skipped`); inside the scanned packages startup still fails, now
  naming the class and the bean (issue #34).

## Unreleased

### Added

- **Outcome events** (`io.github.gkosharovdev.sagaforge.core.outcome`): a saga that reaches a terminal status records
  one event in the unit of work that writes the status: `SagaCompleted` (`COMPLETED`), `SagaFailed` with
  `phase() == STEP` (`FAILED`) or `phase() == COMPENSATION` (`COMPENSATION_FAILED`), and `SagaCompensated`
  (`COMPENSATED`). Each carries the saga type and id, the associations, the time and why it ended, never a failure
  message, context value or saga field. `eventId()` is `sagaId:STATUS`; deduplicate on it. The event is the last one
  of its unit of work's batch, so it reaches Spring listeners (`saga-forge.application-events.mode`) and the in-memory
  transport (ordering key `saga:<sagaId>`) like recorded events. It is not a domain event: no saga step can take one.
- **On by default.** Switch them off with `saga-forge.outcome-events.enabled=false` (starter),
  `SagaRuntime.Builder.outcomeEvents(false)` or `SagaFixture.Builder.outcomeEvents(false)`.
- Test fixture: `EventResult.outcomeEvents()`, `Then.expectOutcomeEvent(Class, Predicate)`,
  `Then.expectOutcomeEvent(Class)` and `Then.expectNoOutcomeEvent()`.

### Changed

- **Renamed** `SagaStatus.REQUIRES_INTERVENTION` and `HandlingOutcome.REQUIRES_INTERVENTION` to `COMPENSATION_FAILED`.
  The lifecycle-history kind `REQUIRES_INTERVENTION` is removed: a failed compensation writes one
  `COMPENSATION_FAILED` entry. The telemetry outcome value `requires_intervention` (`saga_forge.saga.ended`,
  `saga_forge.handle` spans) is now `compensation_failed`; update dashboards and alerts.
- **Postgres upgrade**: existing databases apply `schema-upgrade-011.sql` (renames the status, recreates the
  `trigger_iff_compensation` check, deletes the removed history kind's rows) once, while no runtime runs. A new
  database uses `schema.sql` as before.
- **The `FAILED` write can now fail on an outbox error.** It carries the `SagaFailed` event, so with an
  `IN_TRANSACTION` outbox (the in-memory transport) a failure to store it rolls the write back: the instance keeps its
  previous status, the runtime logs `saga.instance.failedNotRecorded` and the exception reaches the caller. With an
  `AFTER_COMMIT` outbox the status stays written and the failure is listed in `SagaHandlingResult.outboxFailures()`,
  which is now allowed for `FAILED` results too.
- Internally every runtime write goes through one unit-of-work type; no public API changes from that.
