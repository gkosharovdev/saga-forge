# Research: Message Operations

**Feature**: [spec.md](spec.md) | **Plan**: [plan.md](plan.md) | **Date**: 2026-12-06

Facts below were checked on master (52fa346) on 2026-12-06.

## R1. How to decide "the sending saga reacted" (FR-008)

**Decision**: Record the sender's reaction on the message when it is set aside, and decide redelivery from that stored
fact inside the store's conditional update. Core gains `core.spi.CommandFailureReaction` (`SENDER_REACTED`, `IGNORED`,
`ANNOUNCED`, `UNKNOWN`) and an overload `CommandReceiver.receiveFailure(CommandFailure, BiConsumer<LocalTransaction,
CommandFailureReaction>)`. The runtime's `CommandFailureHandler` already knows, when it calls the set-aside callback,
which path it is on:

| Path in `CommandFailureHandler` | Callback runs inside | Reaction passed |
|---|---|---|
| step sender, `StartCompensation` committed | the `StartCompensation` work | `SENDER_REACTED` |
| compensation sender, `RecordCompensationCommandFailure` committed | that work | `SENDER_REACTED` |
| any `ignore(...)` (missing, terminal, unknown sender, already compensating) | a standalone `HandleCommand` | `IGNORED` |
| no saga sent it (022 `ReportCommandFailure`) | that work | `ANNOUNCED` |

The relay passes the reaction on to the new `MessageStore.setAside(tx, consumerId, messageId, failure, reason,
reaction)`; Postgres stores it in `sender_reaction`. A redelivery of a saga-scoped command is refused when the stored
reaction is `SENDER_REACTED` (`SENDER_REACTED`) or absent/`UNKNOWN` (`SENDER_REACTION_UNKNOWN`).

**Rationale**:
- The reaction and the set-aside commit in one transaction (012's engine guarantee), so the stored fact is exact and
  there is no race: an operator can only see `SET_ASIDE` after the reaction committed. FR-008's "read in the same
  write" holds trivially, since the check is a `WHERE` clause of the redelivery `UPDATE`.
- No runtime call at redelivery time: the transport's operations need no saga model, lock or `StorageProvider`, and
  a future Kafka transport can do the same.
- Saga state drifts after the reaction (015's resume opens new rounds; `markResolved`), so reading the instance later
  (trigger kind `COMMAND_FAILED`, step and command type) would be fragile; the trigger also carries no command id, only
  the type, so two commands of one type from one step would be indistinguishable.
- A refused redelivery can never fail again and be re-reported, so a `SENDER_REACTED` row is never overwritten with
  `IGNORED`; the store still never downgrades it (defensive).

**Alternatives considered**:
- *Ask the runtime at redelivery* (`CommandReceiver.senderReacted(CommandId)` reading the instance): needs instance
  state that later repairs change; reconstructs a fact that was known exactly once. Rejected.
- *Encode the reaction in `set_aside_reason`*: the reason is cleared by redelivery and is free text shown to operators.
  Rejected.
- *Refuse every saga-scoped redelivery* (spec option A): rejected by the user's answer (option C).

## R2. Messages set aside before this version (no stored reaction)

**Decision**: A saga-scoped command with no stored reaction answers `NOT_APPLIED` / `SENDER_REACTION_UNKNOWN`; it can
be discarded. Events, deadlines and non-saga commands are unaffected (they have no sender to react). Recorded as
G-023-01.

**Rationale**: Every saga-scoped set-aside since 012 went through the reaction, and the common outcome is
`SENDER_REACTED`; refusing is the safe direction. Backfilling from saga state at migration time has R1's fragility.
Adopters upgrading with saga-scoped messages already set aside discard them, or redeliver by hand as today.

## R3. Discard: status, retention and keyed ids

**Decision**: Discard sets `status = 'CANCELLED'`, `consumed_at = now` and the operator action, only `WHERE status =
'SET_ASIDE'`. Retention removes it like other cancelled messages. The 021 revival of a cancelled keyed id
(`REVIVE_CANCELLED`, G-ADOPT-19) gains `AND operator_action IS DISTINCT FROM 'DISCARDED'`, so a later keyed send with
the same key is a skipped repeat (logged `saga.command.duplicate`) until retention removes the discarded row.

**Rationale**: A deadline's cancelled message frees its key because its sender withdrew it; a discarded message was
withdrawn by an operator because it must not run, and an at-least-once policy re-sending the same keyed command after
an event redelivery would otherwise run it. Reusing `CANCELLED` keeps the status set, the CHECK constraint, the health
and gauge logic (set-aside count drops) and retention unchanged. Recorded: G-023-03 (the key is free again after
retention, as G-021-03).

**Alternatives considered**: a new `DISCARDED` status (touches every status switch, the gauge, the health indicator,
CHECK constraints and `MessageStoreContract`; no behaviour needs it). Rejected.

## R4. Redelivery semantics

**Decision**: Keep 007 FR-023: `UNCONSUMED`, `attempts = 0`, due `now`, last failure kept, `set_aside_reason` cleared;
plus the operator action and `set_aside_at` cleared; `sender_reaction` kept. The transport's operations signal the
local relay after an applied redelivery (as `MessageStoreQueries.redeliver` does). On a standby instance the leader
picks it up at its next poll (G-013-01).

**Rationale**: The spec assumption (fresh budget) matches existing behaviour and the adopter's expectation; 022
budgets apply per type at lease time, so nothing else changes.

## R5. Where the operator action lives

**Decision**: Six new nullable columns on `saga_message_store` (V8): `set_aside_at`, `sender_reaction`,
`operator_action`, `operator_name`, `operator_reason`, `operator_at`, with a CHECK that the four operator columns are
all set or all null. `StoredMessage` gains `setAsideAt`, `senderReaction` and `operatorAction` (a value
`OperatorAction`), with a compatibility constructor.

**Rationale**: Columns are queryable and typed; `metadata` is the application's process metadata (019) and is copied
into handler scope on delivery, so operator data there would leak into business code and MDC. Only the latest action
is kept (spec assumption); history lives in the log (G-023-02).

**Alternatives considered**: a `saga_message_operation` history table (full audit; one more table, retention and
contract surface; nobody asked for more than the latest action). Deferred, G-023-02.

## R6. Listing and paging

**Decision**: `MessageQuery` gains `kind` and `afterPosition` (keyset on `position`, which is the append order and the
primary key). A `MessageCursor` token (Base64 of the last position) is returned while a page is full. Default limit
50, maximum 500 for the operator API (the SPI keeps `MAX_LIMIT` 1,000). A single message by id comes with its payload;
an unreadable payload is returned as the stored text (`StoredMessage.payload` is the raw JSON string) instead of being
dropped, as today's `query` drops it.

**Rationale**: `position` is unique and monotonic, so keyset paging returns each row at most once even when rows
change status between pages (FR-003); 015 uses the same shape with `PageCursor`. `PageCursor` is instance-specific
(`lastModifiedAt`, `sagaId`), so a separate small cursor type is clearer than overloading it.

## R7. A transport-agnostic operator API in core

**Decision**: `core.operations.MessageOperations` (`list`, `find`, `redeliver`, `discard`), beside `SagaOperations`,
returning `MessagePage` and the sealed `MessageOperationResult` (`Applied(StoredMessage)`, `NotApplied(
MessageRejection, MessageStatus)`). Implementations: the in-memory transport's `MessageStoreQueries` (which already is
the operator view) and the fixture's `FixtureMessageOperations`. The starter's endpoint depends only on the
interface.

**Rationale**: Principle I (Spring stays in the starter; the endpoint works with a future Kafka transport); the
abstraction has two implementations and three callers (endpoint, fixture tests, transport tests), satisfying "test an
abstraction first". Store-level writes return the same result type so the conditional update and its answer are one
statement.

**Alternatives considered**: putting the endpoint directly on `MessageStoreQueries` (couples the starter to one
transport, and the fixture could not share the vocabulary). Rejected.

## R8. Actuator endpoint

**Decision**: A new endpoint `sagamessages` (`@Endpoint(id = "sagamessages", defaultAccess = Access.READ_ONLY)`):
`GET /actuator/sagamessages` (listing), `GET /actuator/sagamessages/{messageId}` (one, with payload),
`POST /actuator/sagamessages/{messageId}/{action}` with `{"reason": "..."}`, `action` ∈ `redeliver`, `discard`.
401 without a principal, 400 for an unknown action or bad reason, 404 not found, 409 not applied, 503 when no
`MessageOperations` is available (Modulith interop, or a store without support for listing). Created when the
transport is configured; `SagaForgeEndpoint` unchanged.

**Rationale**: Mirrors 015's `sagas` endpoint exactly (FR-016) and lets security teams grant `sagas` and
`sagamessages` separately. Boot endpoint ids must be lowercase letters and digits to avoid Boot's id warnings, hence
`sagamessages` rather than `saga-messages`; a bare `messages` could clash with an application's own endpoint.

## R9. Spring Modulith interop

**Decision**: `ModulithMessageStore` keeps the SPI defaults, which throw `UnsupportedOperationException` for the new
writes; `MessageStoreQueries` maps that to `NotApplied(NOT_SUPPORTED, null)`; under interop the starter registers no
`MessageOperations` bean and the endpoint answers 503 naming Modulith's event publication registry. G-023-05.

## R10. Telemetry and logs

**Decision**: `TransportInstrumentation` gains counter `saga_forge.message.operations` with attributes
`saga_forge.message.action` (`redeliver`, `discard`) and `saga_forge.message.result` (`applied` or the lower-cased
`MessageRejection`). Logs: `saga.transport.message.redelivered` / `saga.transport.message.discarded` at INFO with
`message=`, `payloadType=`, `kind=`, `orderingKey=`, `operator=`, `reason=`; `saga.transport.message.operation.refused`
at DEBUG with `result=`. The reason text is logged as given (operator-supplied; same as 015's repairs).

## R11. Fixture

**Decision**: The fixture keeps each given-up outbox command (today only reported in `EventResult.setAside()`) in a
`SetAsideCommands` register until `reset()`, keyed by its message id (`commandId.value()`), with the reaction its
`receiveFailure` passed. `SagaFixture.messages()` returns a `MessageOperations` over it; `whenMessageOperator(
Consumer<MessageOperations>)` collects what a redelivery caused, like `whenOperator`. `CommandSetAside` gains
`messageId()`. `Then.expectCommandDiscarded(Class<?>)`. A redelivery re-runs the command through `LoopBackTransport`
with a fresh attempt count. Spring test mode reaches it through the attached fixture.

**Rationale**: The fixture has no message store (009); a small register is enough and keeps parity with the relay's
rules (refusal on `SENDER_REACTED`), tested by a parity case in `OutboxCommandFailureParityTest`.

## Gaps to record in memory.md (during implementation)

- **G-023-01**: saga-scoped messages set aside before V8 have no stored reaction and cannot be redelivered.
- **G-023-02**: only the latest operator action is stored with a message; earlier ones are in logs only.
- **G-023-03**: a discarded keyed message holds its key until retention removes it, then the key is free (as G-021-03).
- **G-023-04**: a Kafka transport must implement `MessageOperations` and store the sender reaction.
- **G-023-05**: no message operations under Spring Modulith interop.
- **G-023-06**: a redelivery on a standby instance waits for the leader's poll (as G-013-01).
- **G-023-07**: no bulk operations (as G-015-05).
- G-ADOPT-16 closes when this ships.
