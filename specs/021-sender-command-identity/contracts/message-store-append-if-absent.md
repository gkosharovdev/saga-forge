# Contract: `MessageStore.appendIfAbsent`, `reschedule` and `Outbox.reschedule` (021)

SPI in `saga-forge-core` (`core.spi.store.MessageStore`, `core.spi.Outbox`). Implemented by `PostgresMessageStore`,
`ModulithMessageStore` (append only), the transport test-jar's `InMemoryMessageStore` and `PausingMessageStore`, and
covered by `MessageStoreContract`.

## `MessageStore`

```java
/**
 * Stores each entry whose message id no retained message has, in any status, in tx; returns the ids it did not
 * store. Atomic against concurrent calls: of two transactions appending the same id, exactly one stores it once both
 * commit, and neither throws for it.
 * @throws UnsupportedOperationException by default
 */
default Set<String> appendIfAbsent(LocalTransaction tx, List<NewMessage> entries);

/**
 * Moves the due time of messageId to notBefore in tx when, at {@code at}, it is UNCONSUMED, not leased, has a due
 * time and has no failed attempt; returns whether it did.
 * @throws UnsupportedOperationException by default
 */
default boolean reschedule(LocalTransaction tx, String messageId, Instant notBefore, Instant at);
```

`append` is unchanged: a duplicate id still throws `DuplicateMessageException`.

### Contract cases (`MessageStoreContract`, every store)

| # | Case | Expected |
|---|---|---|
| A1 | `appendIfAbsent` of a new id | stored as `append` would store it (same fields); returns `{}` |
| A2 | same id again, after commit, message `UNCONSUMED` | returns `{id}`; one row; first payload kept |
| A3 | same id, message `CONSUMED` / `SET_ASIDE` | returns `{id}`; status unchanged |
| A3b | same id, message `CANCELLED` (SF-26, 2026-12-06) | returns `{}`; the entry replaces it: `UNCONSUMED`, new values, new position, no attempts; a rollback leaves it `CANCELLED` |
| A4 | same id after `purgeConsumed` removed it | stored again; returns `{}` |
| A5 | two entries with the same id in one call | one stored; returns `{id}` |
| A6 | two transactions append the same id concurrently, both commit | one row; one call returns `{}`, the other `{id}`; no exception |
| A7 | the first of A6's transactions rolls back | the second stores it |
| A8 | `appendIfAbsent` then the transaction rolls back | nothing stored; the id is free |
| A9 | `append` of an id stored by `appendIfAbsent` | `DuplicateMessageException` (unchanged contract) |
| R1 | `reschedule` of a pending scheduled message | `true`; `lease` does not return it before the new time and returns it at it |
| R2 | `reschedule` to a past time | `true`; leasable at once |
| R3 | `reschedule` of a leased, consumed, set-aside, cancelled or unknown id | `false`; nothing changes |
| R4 | `reschedule` of a pending message with no due time | `false` |
| R5 | `reschedule` of a pending message with `attempts > 0` | `false` |
| R6 | `reschedule` then rollback | due time unchanged |

A6 and A7 need two real transactions: Postgres runs them in the container suite; the in-memory stores run them with
two `InMemoryTransactionBoundary` transactions on two threads.

## Postgres

- `appendIfAbsent`: per entry, `INSERT INTO saga_message_store (...) VALUES (...) ON CONFLICT (message_id) DO NOTHING
  RETURNING message_id`, binding the row exactly as `append` does (shared binder). No row returned → skipped.
- `reschedule`: `UPDATE saga_message_store SET not_before = ?, next_attempt_at = ? WHERE message_id = ? AND status =
  'UNCONSUMED' AND (leased_until IS NULL OR leased_until <= ?) AND not_before IS NOT NULL AND attempts = 0`; one row
  updated → `true`.
- SQL errors: `tx.setRollbackOnly()` and `UncheckedSqlException`, as elsewhere in the store.
- No schema change (FR-017).

## Modulith interop

`ModulithMessageStore.appendIfAbsent` builds the `TargetEventPublication`, inserts the delivery record with `ON
CONFLICT (message_id) DO NOTHING`, and creates the registry publication only for inserted records (research R11).
`reschedule` throws `UnsupportedOperationException` with the same text as its refusal of due times.

## `Outbox`

```java
/**
 * Moves a stored scheduled message's due time in the active transaction (TransactionBoundary#current()); returns
 * whether it did, by the rule of MessageStore#reschedule.
 * @throws UnsupportedOperationException by default
 */
default boolean reschedule(String messageId, Instant notBefore);
```

Implemented by the in-memory transport's outbox (through its `Relay`), the fixture's `LoopBackTransport`; forwarded
by `ApplicationEventPublishingOutbox` and `TransactionAwareOutbox`. `ImmediateDispatchOutbox` keeps the default: it
cannot schedule, so `schedule` already fails there.

## The appender's split

The in-memory transport's `LogAppender` stores a batch as:

1. entries whose `CommandId` is keyed (outbox commands and scheduled commands): `appendIfAbsent`;
2. all others: `append`, as today.

For each id returned by step 1 it writes `saga.command.duplicate` and increments `saga_forge.command.duplicates`.
Both steps run in the unit of work's transaction, so a rollback removes both.
