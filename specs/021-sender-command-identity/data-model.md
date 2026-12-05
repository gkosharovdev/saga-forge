# Data Model: Sender-Supplied Command Identity (021)

Types are listed by module. "New" types are public unless marked package-private. Decisions behind each shape are in
[research.md](research.md) (R-numbers). No table or column changes: `saga_message_store.message_id` is already `UNIQUE`.

## Core (`saga-forge-core`)

### `core.command.IdempotencyKey` (new, final record)

| Component | Type | Rule |
|---|---|---|
| `parts` | `List<String>` | 1 to 16 parts; each non-null, non-blank, at most 1,024 characters; copied with `List.copyOf` |

- Factory: `static IdempotencyKey of(String first, String... more)`.
- `equals`/`hashCode`: record semantics over the part list (order matters).
- `toString()`: parts joined with `/`, for logs only.
- Errors: `IllegalArgumentException` naming the rule broken (no parts, blank part number n, part too long, too many
  parts). The gateway re-throws it after marking the unit of work for rollback, and adds the command type to the
  message (spec Edge Cases).

### `core.command.CommandId` (changed record)

| Component | Type | Change |
|---|---|---|
| `sagaId`, `stepName`, `commandType`, `ordinal`, `value`, `sagaScoped` | as today | unchanged |
| `keyed` | `boolean` | **new**: the value was derived from an `IdempotencyKey` |

Valid combinations (canonical constructor):

| sagaScoped | keyed | sagaId / stepName | ordinal | value |
|---|---|---|---|---|
| true | false | non-blank | ≥ 1 | position-derived (`of`) |
| true | true | non-blank | ≥ 1 | key-derived (`keyed(...).inStep(...)`) |
| false | true | null | 0 | key-derived (`keyed`) |
| false | false | null | 0 | random (`unscoped`) |

New members:

- `CommandId(String sagaId, String stepName, String commandType, int ordinal, String value, boolean sagaScoped)`:
  secondary constructor, `keyed = false` (source compatibility).
- `static CommandId keyed(Class<?> commandType, IdempotencyKey key)`: unscoped keyed identity; value per R2.
- `CommandId inStep(String sagaId, String stepName, int ordinal)`: copy with the saga scope added, value unchanged;
  `IllegalStateException` unless this identity is keyed and unscoped.

### `core.command.ScheduledCommandId` (changed record)

- New: `static ScheduledCommandId of(Class<?> commandType, IdempotencyKey key)` = `new
  ScheduledCommandId(CommandId.keyed(commandType, key).value())`.

### `core.command.CommandGateway` (changed interface)

New default methods (each throws `UnsupportedOperationException` unless overridden; the runtime overrides all):
`send(Object, IdempotencyKey)`, `schedule(Object, Instant, IdempotencyKey)`, `reschedule(ScheduledCommandId,
Instant)`. See [contracts/gateway-and-identity.md](contracts/gateway-and-identity.md).

### `core.spi.Outbox` (changed SPI)

- New default `boolean reschedule(String messageId, Instant notBefore)`; throws `UnsupportedOperationException`.

### `core.spi.store.MessageStore` (changed SPI)

- New default `Set<String> appendIfAbsent(LocalTransaction tx, List<NewMessage> entries)`; returns the ids not stored.
- New default `boolean reschedule(LocalTransaction tx, String messageId, Instant notBefore, Instant at)`.

Both throw `UnsupportedOperationException` by default. See
[contracts/message-store-append-if-absent.md](contracts/message-store-append-if-absent.md).

`NewMessage`, `StoredMessage`, `OutgoingMessages`, `ScheduledMessage` and `OutboxCommand` are unchanged: a keyed
entry is recognised by `commandId().keyed()`.

## Runtime (`saga-forge-runtime`, all package-private in `runtime.internal`)

| Type | Change |
|---|---|
| `EngineCommandGateway` | implements the three new methods; keyed `send` builds `CommandId.keyed`, and in a saga step adds `inStep(sagaId, step, nextOrdinal)`; keyed `schedule` uses the keyed value as message id |
| `CommandIds` | `nextOrdinal(Class<?>)` split out of `next(...)`, so a keyed send in a step counts its ordinal without computing a position value |
| `UnitOfWork` / `BoundUnitOfWork` | a set of keyed values handled or stored in this unit of work (R9); `rescheduleScheduled(messageId, at)` replaces a batch entry or returns `false` |
| `Diagnostics` | `commandSkipped` reports `keyed=true` for a keyed repeat |
| `SagaInstrumentation` | command span attribute `saga_forge.command.keyed` |

## Transport (`saga-forge-transport-inmemory`)

| Type | Change |
|---|---|
| `internal.LogAppender` | splits a batch into keyed and unkeyed entries; keyed ones go through `appendIfAbsent`; logs and counts the skipped ids |
| `internal.Relay`, `InMemoryTransport` outbox | `reschedule(messageId, at)` → `store.reschedule(tx, messageId, at, clock.instant())` in the active transaction |
| `internal.TransportInstrumentation` | counter `saga_forge.command.duplicates` |
| test-jar `InMemoryMessageStore`, `PausingMessageStore` | implement both new store methods under the store lock |
| test-jar `MessageStoreContract` | new cases (contract file) |

## Postgres (`saga-forge-storage-postgres`)

| Type | Change |
|---|---|
| `PostgresMessageStore` | `appendIfAbsent` (`ON CONFLICT (message_id) DO NOTHING RETURNING message_id`, one execution per entry); `reschedule`; package-visible `appendDeliveryRecordIfAbsent` for the Modulith store; one shared row binder with `append` |
| `PayloadCodec` | `encodeCommandId` writes `keyed`; `decodeCommandId` reads a missing `keyed` as `false` |

## Starter, Spring test mode, fixture

| Type | Change |
|---|---|
| `spring.modulith.ModulithMessageStore` | `appendIfAbsent` (R11); `reschedule` throws like its scheduling path |
| `spring.events.ApplicationEventPublishingOutbox` | forwards `reschedule` |
| `spring.test.TransactionAwareOutbox` | forwards `reschedule` |
| `test.LoopBackTransport` | keeps keyed message ids stored until `reset()`; skips a repeat and writes the diagnostic; forwards `reschedule` |
| `test.ScheduledMessages` | `reschedule(messageId, at)` |

## State: a keyed message's life

```text
send/schedule(c, k)              ┌──────────── reschedule(id, t) ─────────┐
      │                          ▼                                        │
      └─ appendIfAbsent ──► UNCONSUMED (due, attempts 0) ─────────────────┘
               │ (id exists:     │  lease ─► delivered ─► CONSUMED ─┐
               │  skipped,       │  cancel ─► CANCELLED ────────────┤
               │  diagnostic)    │  failures ─► SET_ASIDE           │
               ▼                                                    ▼
         nothing stored                              retention sweep removes it: key free again
```

A keyed `send`/`schedule` for an id in any box above stores nothing; `reschedule` and `cancel` act only in the
`UNCONSUMED (due, attempts 0, not leased)` box.

## Design review (effective-java, clean-code-java, solid-design-review)

Applied to the types above before they were written into the contracts.

**Strengths**

- `IdempotencyKey` and the changed `CommandId` are immutable records with validation in the canonical constructor and
  defensive copying of the list (Effective Java Items 17, 49, 50).
- Static factories with intention-revealing names: `IdempotencyKey.of`, `CommandId.keyed`, `ScheduledCommandId.of`
  (Item 1). `inStep` is a copy-with method, so there is one way to build a keyed value (Item 52 avoided).
- `appendIfAbsent` is a new method beside `append` rather than a change to `append`'s meaning ([OCP]); every existing
  caller and the existing contract cases keep their behaviour.
- No new class hierarchy (constitution, Development Workflow); no new SPI type: the change adds methods to existing
  SPIs, each with a concrete caller (`LogAppender`, `EngineCommandGateway`) and contract tests.

**Concerns and how they are handled**

- [LSP] Default methods that throw `UnsupportedOperationException` (`CommandGateway.send(…, key)`, `schedule(…, key)`,
  `reschedule`; `Outbox.reschedule`; `MessageStore.appendIfAbsent`, `reschedule`). Accepted, as in 017: they exist so
  third-party implementations and hand-written doubles keep compiling on a minor release; every shipped implementation
  overrides them, the contract suites require them, and the Javadoc states it. Revisit at 1.0 (making them abstract).
- [Clean] Boolean record components `sagaScoped` and `keyed` read as adjectives, not `is…` predicates. Kept for
  consistency with the existing `sagaScoped` accessor; records cannot rename accessors without breaking callers.
- [Clean] Flag argument avoided: no `send(command, boolean deduplicate)`; the key's presence is the switch, expressed
  by overloading on a distinct type.
- [ISP] `CommandGateway` grows from three to six methods. Reschedule and cancel by key reuse the handle instead of
  adding two more by-key methods (R4).
- [SRP] `LogAppender` gains the keyed/unkeyed split and the duplicate report. Both are about appending one batch; the
  report goes through the existing diagnostics and instrumentation collaborators, so no new responsibility is mixed
  in.
- Effective Java Item 62 (strings where other types fit): the message id stays a `String` in the store SPI, as today;
  the gateway-level handle is the typed `ScheduledCommandId`.
