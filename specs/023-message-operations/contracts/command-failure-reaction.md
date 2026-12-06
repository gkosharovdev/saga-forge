# Contract: telling the transport how the sender reacted (core SPI, runtime, relay)

## SPI (`core.spi.CommandReceiver`)

```java
// New overload. Same obligations and guarantees as the 012 method; additionally the engine passes,
// with the transaction, how the report was handled. Default: calls the 012 method, passing UNKNOWN.
default void receiveFailure(CommandFailure failure,
    BiConsumer<LocalTransaction, CommandFailureReaction> inTransaction);
```

The runtime overrides both overloads; the 012 one delegates to the new one, ignoring the reaction. Transports written
for 023 call the new one. The callback is still called exactly once, in a transaction that commits together with the
reaction.

## Runtime (`CommandFailureHandler`)

| Path | Reaction passed to the callback |
|---|---|
| step sender, `StartCompensation` admitted and performed | `SENDER_REACTED` |
| compensation sender, `RecordCompensationCommandFailure` admitted and performed | `SENDER_REACTED` |
| `ignore(...)`: missing instance, unknown sender, work skipped (terminal, already compensating, not compensated) | `IGNORED` |
| no saga sent it, `ReportCommandFailure` | `ANNOUNCED` |

If the work rolls back, the callback's write rolls back with it (unchanged from 012), so a stored `SENDER_REACTED`
always matches a committed reaction.

## Relay (in-memory transport)

Calls the new overload and passes the reaction to `MessageStore.setAside(tx, consumerId, messageId, failure, reason,
reaction)`. The 022 fallback for a pre-022 receiver (sets a non-saga command aside itself) passes `UNKNOWN`. Events,
deadlines and unreadable messages that are not saga-scoped commands are set aside with a null reaction.

## Fixture

`LoopBackTransport` calls the same overload and keeps the reaction in `SetAsideCommands`, so
`FixtureMessageOperations.redeliver` applies the same rule as the store (parity case).

## Property 54 (added to `.kiro/specs/saga-forge-framework/design.md`)

*For any* set-aside message and any interleaving of operator writes, deliveries, restarts and keyed appends: (a) at
most one operator write applies per set-aside episode; (b) a discarded message is never delivered; (c) a saga-scoped
command whose sending instance reacted to its failure is never delivered again; (d) every applied write leaves the
operator, reason and time readable on the message until retention removes it.
