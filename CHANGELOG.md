# Changelog

All notable changes to Saga Forge. Versions follow the `vX.Y.Z` release tags.

## 0.9.0 (unreleased)

### Added

- **Stable message names** (`specs/024-stable-message-names`, booking-service SF-28). `@Command`, `@DomainEvent` and
  `@Saga` gain `name`, defaulting to the fully qualified class name, so an unchanged application computes the same
  `CommandId`s, `ScheduledCommandId`s and stored types as before. A class moved with its old class name as `name`
  keeps its scheduled commands (cancel, reschedule), keyed deduplication, stored messages and running saga instances.
  Stored payload types are read through `core.spi.model.MessageTypes` (the starter registers one bean; hand-assembled
  hosts pass it to the new `PostgresMessageStore` constructor). Rules R35 (name format) and R36 (unique names; startup
  fails naming both types); vocabularies that name one type must agree (R30). jMolecules events take
  `@DomainEvent(namespace, name)` with `saga-forge.jmolecules.event-names=true`. Guide page "Renaming and moving types".

## 0.8.0

### Added

- **Message operations** (`specs/023-message-operations`). Operators list, redeliver and discard set-aside messages
  without SQL, with who and why recorded on the message. `core.operations.MessageOperations` (`list` with
  `MessageListing` and a keyset `MessageCursor`, `find`, `redeliver`, `discard`, each write taking an `OperatorRequest`
  and returning `MessageOperationResult`); the in-memory transport's `MessageStoreQueries` implements it, wakes the
  relay on a redelivery, logs `saga.transport.message.redelivered`/`.discarded` and counts
  `saga_forge.message.operations`. A saga's command whose saga already reacted to its failure (compensated, or
  recorded a failed compensation) is never redelivered: the runtime tells the transport how it handled each report
  (`CommandFailureReaction`, through the new `CommandReceiver.receiveFailure` overload), stored with the set-aside. A
  discarded message is `CANCELLED`, never delivered, and its keyed id is not reused while retained. The starter's
  `sagamessages` Actuator endpoint (writes behind `management.endpoint.sagamessages.access=unrestricted`, 503 under
  Spring Modulith interop); the fixture's `messages()`, `whenMessageOperator(...)` and `expectCommandDiscarded(...)`,
  also in Spring test mode. Postgres V8 adds six columns to `saga_message_store` (`schema-upgrade-023.sql`).

### Deprecated

- `MessageStoreQueries.redeliver(String)`: use `redeliver(String, OperatorRequest)`, which records the operator and
  refuses a command whose saga reacted.

## 0.7.0

### Added

- **Sender-supplied command identity** (`specs/021-sender-command-identity`). `CommandGateway.send(command,
  IdempotencyKey)` and `schedule(command, at, IdempotencyKey)` give the command a key-derived `CommandId`
  (`CommandId.keyed(type, key)`, the same whoever sends it and however often). An outbox or scheduled command with the
  same type and key is stored and handled once while its message is retained: a repeat stores nothing, returns
  normally, logs `saga.command.duplicate` and counts `saga_forge.command.duplicates`. A policy that an at-least-once
  listener runs again no longer stores a second command, and its handler keeps one idempotency path
  (`commandId.value()`). See the new guide page "Commands from policies". A cancelled command frees its key: a later
  keyed `schedule` or `send` stores it again under the same handle (booking-service SF-26).
- `CommandGateway.reschedule(ScheduledCommandId, Instant)` moves a waiting scheduled command (keyed or not);
  `ScheduledCommandId.of(type, key)` computes a keyed command's handle for `reschedule` and `cancel`.
- SPI defaults: `Outbox.reschedule`, `MessageStore.appendIfAbsent` and `MessageStore.reschedule`, implemented by the
  in-memory transport, `PostgresMessageStore` (no schema change: the primary key deduplicates) and, for keyed sends,
  the Spring Modulith interop store (which still refuses due times, so no reschedule). The test fixture and the Spring
  context test mode keep a key used until `reset()`.
- Telemetry: span attribute `saga_forge.command.keyed`.
- **Failure classification without marker interfaces** (`specs/022-outbox-failure-policy`). `core.failure.FailureClassifier`
  and `FailureClassifiers` decide `FINAL` or `TRANSIENT` before the `TransientFailure`/`FinalFailure` markers, for
  steps and outbox commands alike; `ExceptionTypeClassifier` names exception types final or transient. Builders:
  `SagaRuntime.Builder.failureClassifier(s)`, `InMemoryTransport.Builder.failureClassifier(s)`,
  `SagaFixture.Builder.failureClassifier(s)`. Starter: `saga-forge.failures.final-types`/`transient-types`,
  `FailureClassifier` beans in `@Order`, and, with Resilience4j on the class path, an adapter that names an open
  breaker or a full bulkhead transient (`saga-forge.failures.resilience4j.enabled`). A jMolecules-only domain no longer
  needs a wrapping exception to stop a retry. See the new guide page "Failure classification".
- **Per-command retry budgets**: `@Command(delivery = OUTBOX, retry = @RetryPolicy(...))` (scanner rule R34) and
  `saga-forge.transport.commands[<type>].max-attempts`/`initial-backoff`/`multiplier`/`max-backoff`; the transport's
  global settings stay the default.
- **Cause chains on failures**: `FailureCauses` (exception types outermost first, at most 16, and the deciding type)
  beside `causeType` on `CommandFailure`, `CompensationTrigger`, `OutcomeTrigger` and `SagaFailure`. Postgres stores
  it in `failure_causes`: **schema version V7** (`V7__failure_causes`, `schema-upgrade-022.sql`); `initialize-schema=migrate`
  applies it.
- **`CommandFailed`** (`core.command`): when the outbox gives up on a command no saga sent, one `CommandFailed` event
  (command id, keyed under 021, type, classification, causes, attempts) is stored with the set-aside and delivered to
  the application's listeners, to no saga. `saga-forge.command-failed-events.enabled` /
  `SagaRuntime.Builder.commandFailedEvents`; fixture `EventResult.commandFailures()`, `Then.expectCommandFailed`/
  `expectNoCommandFailed`.
- Guide recipe "Resilience4j inside a command handler", including what an outbox handler's transaction holds during a
  remote call (measured: a pooled connection, no open database transaction; none with `LazyConnectionDataSourceProxy`).
- The `sagaforge` Actuator endpoint shows a `failures` object (classifiers, command budgets, `CommandFailed` switch).
- Diagnostics and telemetry name the classification's source and deciding type.

### Changed

- **Non-saga outbox commands that fail for good now publish `CommandFailed`** (before: set aside silently). Turn it off
  with `saga-forge.command-failed-events.enabled=false`.
- **A `@CommandHandler` bean behind an interface-based (JDK) proxy now fails startup**, naming the bean (before: it
  started and failed at the first handling). Use class-based proxies, Spring Boot's default.
- **An `Outbox` bean registered also as the `EventDispatcher` stays the dispatcher** when the starter wraps it to
  publish application events (the roles come from the bean's declared type); a bean registered as an `Outbox` and any
  other Saga Forge SPI fails startup naming the two-bean rule.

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
