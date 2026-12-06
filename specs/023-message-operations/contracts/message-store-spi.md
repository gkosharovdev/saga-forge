# Contract: `MessageStore` operator additions (core SPI)

Package `io.github.gkosharovdev.sagaforge.core.spi.store`. Implemented by `InMemoryMessageStore` (transport test-jar)
and `PostgresMessageStore`; `ModulithMessageStore` keeps the defaults. Covered by `MessageStoreContract`.

```java
// Sets the message aside as setAside(tx, consumerId, messageId, failure, reason) does, also storing
// setAsideAt = failure.at() and the sender's reaction. Never replaces a stored SENDER_REACTED.
// Default: delegates to the 012 method, dropping the reaction (it reads back as null).
default void setAside(LocalTransaction tx, String consumerId, String messageId,
    DeliveryFailure failure, String reason, CommandFailureReaction reaction);

// The message with messageId, with its payload (an unreadable payload as its stored text). Default:
// UnsupportedOperationException.
default Optional<StoredMessage> find(String messageId);

// Default: UnsupportedOperationException.
default MessageOperationResult redeliver(String messageId, OperatorAction action, Instant now);
default MessageOperationResult discard(String messageId, OperatorAction action, Instant now);
```

`query(MessageQuery)` honours the new `kind` and `afterPosition` (`position > afterPosition`).

## Rules

1. **One holder decides and writes.** Each write holds the message while it decides and writes (Postgres: `SELECT …
   FOR UPDATE`, then `UPDATE … RETURNING`, in one transaction; in memory: under the store's lock). The decision is
   `StoredMessage.redeliveryRefusal()` / `discardRefusal()`, shared by every store and the fixture. Concurrent writes
   on one message: at most one `Applied`; the other sees the new status (`WRONG_STATUS`).
2. **Reaction rule (redeliver only).** A row with `kind = COMMAND` whose command id is saga-scoped is updated only if
   `sender_reaction IN ('IGNORED', 'ANNOUNCED')`. Otherwise: `SENDER_REACTED` → `SENDER_REACTED`; null or `UNKNOWN` →
   `SENDER_REACTION_UNKNOWN`; the result names `commandId.sagaId()`.
3. **Redeliver writes** `status UNCONSUMED, attempts 0, next_attempt_at now, set_aside_reason NULL, set_aside_at NULL,
   operator_* = action`; keeps `last_failure`, `sender_reaction`, payload, position.
4. **Discard writes** `status CANCELLED, consumed_at now, set_aside_reason NULL, set_aside_at NULL, operator_* =
   action`. A discarded row is never leased, never revived by `append`/`appendIfAbsent` with the same id (the id is
   reported as skipped), and removed by `purgeConsumed` like any cancelled row.
5. **Own transaction.** Both writes run in a short transaction of their own (like `redeliver(String, Instant)`), not
   in a caller's unit of work.
6. **The 007 `redeliver(String, Instant)`** keeps its behaviour (no reaction rule, no operator action) for
   compatibility.

## Contract cases added to `MessageStoreContract`

- redeliver applied: state as rule 3; position unchanged; leasable at once.
- redeliver/discard on unconsumed, consumed, cancelled, unknown → the matching `NotApplied`.
- saga-scoped command with each reaction (`SENDER_REACTED`, `IGNORED`, `ANNOUNCED`, null) → rule 2.
- event and non-saga command with null reaction → redeliver applied.
- discard applied: never leased (also after `release`), excluded from set-aside counts, revival by keyed append
  skipped, purged after the cutoff.
- `setAside` with reaction stores it and `setAsideAt`; a second `setAside` with `IGNORED` keeps `SENDER_REACTED`.
- listing: `kind` filter; `afterPosition` paging returns each row once while rows change status between pages.
- two threads redelivering one message → exactly one `Applied` (Postgres: container case with two connections).
