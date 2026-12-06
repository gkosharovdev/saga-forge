# Data Model: Message Operations

**Feature**: [spec.md](spec.md) | **Plan**: [plan.md](plan.md) | **Research**: [research.md](research.md)

All new core types are in `saga-forge-core`, JDK only, immutable, validated in their canonical constructors
(`IllegalArgumentException`, as the rest of `core.operations`).

## Core: `core.operations`

### `OperatorActionKind` (enum, new)

`REDELIVERED`, `DISCARDED`.

### `OperatorAction` (record, new)

| Component | Type | Rule |
|---|---|---|
| `kind` | `OperatorActionKind` | non-null |
| `operator` | `String` | non-blank, ≤ `OperatorRequest.MAX_OPERATOR_LENGTH` (200) |
| `reason` | `String` | non-blank, ≤ `OperatorRequest.MAX_REASON_LENGTH` (2,000) |
| `at` | `Instant` | non-null |

Factory: `OperatorAction.of(OperatorActionKind, OperatorRequest, Instant)`.

### `MessageRejection` (enum, new)

`NOT_FOUND`, `WRONG_STATUS`, `SENDER_REACTED`, `SENDER_REACTION_UNKNOWN`, `NOT_SUPPORTED`.

### `MessageOperationResult` (sealed interface, new)

- `Applied(StoredMessage message)`: the message as it is after the write; non-null.
- `NotApplied(MessageRejection reason, MessageStatus actualStatus, String sagaId)`: `actualStatus` null iff `reason`
  is `NOT_FOUND` or `NOT_SUPPORTED`; `sagaId` non-null iff `reason` is `SENDER_REACTED` or `SENDER_REACTION_UNKNOWN`
  (the sending instance, so the operator can look at it through `sagas`).
- `default boolean applied()`.

### `MessageCursor` (record, new)

`long afterPosition` (> 0). `token()` → URL-safe Base64 of `"m1:" + position`; `fromToken(String)` throws
`IllegalArgumentException` for anything else.

### `MessageListing` (record, new) with `Builder`

| Component | Type | Default / rule |
|---|---|---|
| `statuses` | `Set<MessageStatus>` | empty set means `{SET_ASIDE}` |
| `kind` | `MessageKind` | null = any |
| `payloadType` | `String` | null = any |
| `sourceSagaType`, `sourceSagaId` | `String` | both or neither |
| `orderingKey` | `String` | null = any |
| `limit` | `int` | default 50, 1 to 500 |
| `cursor` | `MessageCursor` | null = from the start |

`toQuery()` → `MessageQuery` without payloads, `afterPosition` from the cursor.

### `MessagePage` (record, new)

`List<StoredMessage> messages` (copied), `Optional<MessageCursor> next` (present iff the page is full; the last
message's position).

### `MessageOperations` (interface, new)

See [contracts/message-operations-api.md](contracts/message-operations-api.md).

## Core: `core.spi`

### `CommandFailureReaction` (enum, new)

`SENDER_REACTED` (the sending instance compensated or recorded a failed compensation because of this failure),
`IGNORED` (a saga-scoped report changed nothing), `ANNOUNCED` (no saga sent it; a `CommandFailed` was stored),
`UNKNOWN` (a receiver written before 023). See [contracts/command-failure-reaction.md](contracts/command-failure-reaction.md).

## Core: `core.spi.store` (changed)

### `StoredMessage` (record, three components appended)

| Component | Type | Rule |
|---|---|---|
| `setAsideAt` | `Instant` | non-null iff `status == SET_ASIDE` for rows written by a 023 store; may be null for older rows (then shown from `lastFailure.at`) |
| `senderReaction` | `CommandFailureReaction` | null for events, deadlines and rows before V8; kept across redelivery |
| `operatorAction` | `OperatorAction` | the latest action; null if none |

The 019-shape constructor stays, giving nulls. `withOperatorAction` is not added: stores build rows.

### `MessageQuery` (record, two components appended)

`MessageKind kind` (null = any), `long afterPosition` (≥ 0; 0 = from the start). `matches` checks both. Builder gains
`kind(...)` and `afterPosition(...)`. The 007-shape constructor stays.

### `MessageStore` (interface, four defaulted methods: `setAside` with a reaction, `find`, `redeliver`, `discard`)

See [contracts/message-store-spi.md](contracts/message-store-spi.md).

## Storage: Postgres (V8)

`saga_message_store` gains:

| Column | Type | Meaning |
|---|---|---|
| `set_aside_at` | `TIMESTAMPTZ` | when it was set aside; cleared by redelivery |
| `sender_reaction` | `VARCHAR(16)` | `CommandFailureReaction` name; never downgraded from `SENDER_REACTED` |
| `operator_action` | `VARCHAR(16)` | `REDELIVERED` / `DISCARDED` |
| `operator_name` | `VARCHAR(200)` | |
| `operator_reason` | `VARCHAR(2000)` | |
| `operator_at` | `TIMESTAMPTZ` | |

`CONSTRAINT operator_action_together CHECK ((operator_action IS NULL) = (operator_name IS NULL) AND (operator_action
IS NULL) = (operator_reason IS NULL) AND (operator_action IS NULL) = (operator_at IS NULL))`;
`CHECK (sender_reaction IS NULL OR sender_reaction IN ('SENDER_REACTED','IGNORED','ANNOUNCED','UNKNOWN'))`;
`CHECK (operator_action IS NULL OR operator_action IN ('REDELIVERED','DISCARDED'))`. No index: listing filters on
`status` and pages on the primary key; set-aside rows are few. Existing rows stay valid (all null).

`REVIVE_CANCELLED` (021) gains `AND saga_message_store.operator_action IS DISTINCT FROM 'DISCARDED'`.

## State transitions of a message (operator part)

```text
SET_ASIDE --redeliver (allowed)--> UNCONSUMED  [attempts 0, due now, set_aside_at/reason cleared,
                                               operator_action REDELIVERED, sender_reaction kept]
SET_ASIDE --discard-------------> CANCELLED   [consumed_at now, operator_action DISCARDED; never leased;
                                               not revived by a keyed append; removed by retention]
any other status --redeliver/discard--> unchanged, NotApplied(WRONG_STATUS, status)
```

Redelivery is allowed unless the message is a saga-scoped command (`commandId.sagaScoped()`) whose
`sender_reaction` is `SENDER_REACTED` (→ `SENDER_REACTED`) or null/`UNKNOWN` (→ `SENDER_REACTION_UNKNOWN`). Discard is
always allowed from `SET_ASIDE` and reports nothing.

## Fixture (package-private, `io.github.gkosharovdev.sagaforge.test`)

- `SetAsideCommands`: messageId → (`OutboxCommand` envelope, `CommandSetAside`, reaction, status, operator action);
  cleared by `reset()`; a rollback participant like `KeyedMessageIds`.
- `FixtureMessageOperations implements MessageOperations` over it; redelivery hands the command back to
  `LoopBackTransport` with a fresh attempt count.
- Public: `CommandSetAside.messageId()`, `SagaFixture.messages()`, `SagaFixture.whenMessageOperator(
  Consumer<MessageOperations>)`, `Then.expectCommandDiscarded(Class<?>)`.

## Design review

Applying `effective-java`, `clean-code-java`, `solid-design-review` (proposed for `/speckit-implement`, not loaded;
the review below was re-read against their rules during implementation, with these changes):

- The refusal rules live once on `StoredMessage` (`redeliveryRefusal()`, `discardRefusal()`, `redelivered(...)`,
  `discarded(...)`, `isDiscarded()`), so both stores and the fixture decide the same way ([DRY], [EJ 17]).
- `MessageStore` gains a fourth default, `find(messageId)`, for the single-message read with its payload.
- Postgres decides under a row lock (`SELECT … FOR UPDATE`, then `UPDATE … RETURNING`) in one transaction rather than
  with a single conditional `UPDATE`: the refusal needs the row's reaction and command id, and the lock gives the same
  one-winner guarantee (FR-006).

- **[EJ 17] Immutability**: every new type is a record or an enum; `MessagePage` copies its list.
- **[EJ 1] Static factories**: `OperatorAction.of`, `MessageCursor.fromToken`, `MessageListing.builder()`.
- **[EJ 55] Optional for absent results**: `find` → `Optional<StoredMessage>`, `MessagePage.next`. Results of writes
  are a sealed type, not exceptions: a wrong status is an expected outcome (as 015).
- **[SRP]** The store decides and writes in one statement; `MessageStoreQueries` adds signal, log and counter; the
  endpoint maps HTTP. The runtime only labels the path it is on.
- **[OCP/LSP]** New SPI methods are defaults that throw `UnsupportedOperationException`; callers map it to
  `NOT_SUPPORTED`, so an older store stays substitutable for reads.
- **[ISP]** `MessageStore` grows by four defaulted methods. An `OperatorMessageStore` sub-interface was weighed:
  every store implements both, `MessageStoreContract` tests one type, and the starter would need an `instanceof`.
  Accepted as is.
- **[DIP]** The endpoint and the fixture's tests depend on `MessageOperations`, not on the transport.
- **Clean code**: names say the action (`redeliver`, `discard`); no boolean flags in public signatures; the reaction
  is an enum, not a `boolean reacted`, because "unknown" must be distinguishable from "ignored".
