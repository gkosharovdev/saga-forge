# Contract: Idempotency key, keyed `CommandId` and the gateway (021)

Public API in `saga-forge-core`, package `io.github.gkosharovdev.sagaforge.core.command`. Signatures are binding;
Javadoc wording is indicative.

## `IdempotencyKey`

```java
public record IdempotencyKey(List<String> parts) {
  public IdempotencyKey { /* List.copyOf; 1..16 parts; each non-blank, <= 1,024 chars */ }
  public static IdempotencyKey of(String first, String... more);
  @Override public String toString(); // parts joined with "/", for logs only
}
```

| Input | Result |
|---|---|
| `of("request-42")` | one part |
| `of("booking-7", "2027-01-10")` | two parts; not equal to `of("booking-7/2027-01-10")` |
| `of("")`, `of(" ")`, `of("a", (String) null)` | `IllegalArgumentException` |
| 17 parts, or a part of 1,025 characters | `IllegalArgumentException` |

## `CommandId`

```java
public record CommandId(String sagaId, String stepName, String commandType, int ordinal,
                        String value, boolean sagaScoped, boolean keyed) {
  public CommandId(String sagaId, String stepName, String commandType, int ordinal,
                   String value, boolean sagaScoped);              // keyed = false
  public static CommandId of(String sagaId, String stepName, String commandType, int ordinal);            // unchanged
  public static CommandId of(String sagaId, String stepName, String commandType, int ordinal, String occurrence); // unchanged
  public static CommandId unscoped(String commandType);                                                    // unchanged
  public static CommandId keyed(Class<?> commandType, IdempotencyKey key);                                  // new
  public CommandId inStep(String sagaId, String stepName, int ordinal);                                    // new
}
```

Guarantees:

1. `keyed(T, k).value()` is a lower-case version 3 UUID string, a pure function of `T.getName()` and `k.parts()`,
   computed as in research R2; a golden-value test pins it for three inputs.
2. `keyed(T, k).equals(keyed(T, k))`; `keyed(T, k).value()` differs from `keyed(U, k).value()` for `T != U` and from
   `keyed(T, k2).value()` for `k.parts() != k2.parts()` (up to UUID collision).
3. `keyed(T, k).inStep(s, n, i).value()` equals `keyed(T, k).value()`; it is `sagaScoped` and `keyed`.
4. `inStep` on an identity that is not keyed, or already saga-scoped: `IllegalStateException`.
5. No keyed value equals an `of(...)` value (distinct namespace, R2).

## `ScheduledCommandId`

```java
public static ScheduledCommandId of(Class<?> commandType, IdempotencyKey key); // value = CommandId.keyed(type, key).value()
```

## `CommandGateway`

```java
void send(Object command);                                            // unchanged
default void send(Object command, IdempotencyKey key);                // new
default ScheduledCommandId schedule(Object command, Instant at);      // unchanged
default ScheduledCommandId schedule(Object command, Instant at, IdempotencyKey key); // new
default boolean reschedule(ScheduledCommandId id, Instant at);        // new
default boolean cancel(ScheduledCommandId id);                        // unchanged
```

Each new default throws `UnsupportedOperationException`; the runtime's gateway implements them.

### `send(command, key)`

| Context | Delivery of `command`'s type | Behaviour |
|---|---|---|
| outside a saga | `OUTBOX` | stores the command with message id and `CommandId` = `keyed(type, key)`; if the store holds that id in any status, stores nothing, logs `saga.command.duplicate`, counts it, and returns normally |
| outside a saga | `IN_UNIT_OF_WORK` | runs the handler now with `CommandId` = `keyed(type, key)`; a repeat in the same unit of work is skipped |
| saga step | `OUTBOX` | as above, `CommandId` = `keyed(type, key).inStep(sagaId, step, ordinal)`; the step records the value as handled |
| saga step | `IN_UNIT_OF_WORK` | as above with the in-step identity; a retried attempt skips it if the earlier attempt handled it |

Errors (the unit of work is marked rollback-only, as for `send(command)`): `key == null` →
`IllegalArgumentException`; command not a `@Command`, no handler, outbox without command support → as for
`send(command)`; the store does not implement `appendIfAbsent` → `UnsupportedOperationException` naming the store.

### `schedule(command, at, key)`

- Requires an `OUTBOX` command type and a scheduling outbox, as `schedule(command, at)`.
- The stored message's id and the returned handle's value are `keyed(type, key).value()`; its `CommandId` is that
  identity, with `inStep(...)` inside a saga step.
- If a message with that id is retained in any status (including one stored by `send(command, key)`): stores nothing,
  logs and counts the duplicate, and returns the same handle. The first stored due time and payload stand.

### `reschedule(id, at)`

- `at == null` or `id == null` → `IllegalArgumentException`.
- If `id` names a command scheduled earlier in the current unit of work: its due time in the batch becomes `at`;
  returns `true`.
- Otherwise, if the store holds `id` as a pending scheduled message (not leased, no failed attempt): sets its due time
  to `at` in the unit of work's transaction (its own unit of work outside one) and returns `true`.
- Otherwise (unknown, being delivered, consumed, set aside, cancelled, not scheduled, already retried): returns `false`
  and changes nothing.
- A past `at` makes the command due at once.
- Works on both keyed handles and handles returned by `schedule(command, at)`.

### Cancel by key

`cancel(ScheduledCommandId.of(type, key))`: unchanged semantics of `cancel`. A cancelled keyed message stays retained,
so a later `schedule` or `send` with that key within retention stores nothing (spec US3 scenario 3).

## Observability

| Signal | Name | Fields |
|---|---|---|
| diagnostic (INFO) | `saga.command.duplicate` | `commandType`, `commandId`, `sagaId` (when saga-scoped), no payload |
| diagnostic (existing) | `saga.command.skipped` | gains `keyed=true` for a keyed repeat in one unit of work |
| counter | `saga_forge.command.duplicates` | `saga_forge.command.type` |
| span attribute | `saga_forge.command.keyed` | on the existing command span |
