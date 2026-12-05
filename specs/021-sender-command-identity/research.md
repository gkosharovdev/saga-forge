# Research: Sender-Supplied Command Identity (021)

All facts below were checked against the code on branch `021-sender-command-identity` (master at 0.7.0-SNAPSHOT,
2026-12-03). Each section is a decision, its rationale and the alternatives rejected. Spec decisions D1 to D8 are taken
as given; this file settles how they are built.

## R1. The key is a value type, `IdempotencyKey`

**Decision**: a public final record `core.command.IdempotencyKey(List<String> parts)` with `IdempotencyKey.of(String
first, String... more)`. The canonical constructor copies the list (`List.copyOf`), rejects an empty list and any null
or blank part, and caps a part at 1,024 characters and the list at 16 parts (the same order of limits as
`SagaMetadata`). `toString()` joins the parts with `/` for logs only; it is never parsed.

**Rationale**: the spec calls it the command key; "idempotency key" is the name the community already uses for exactly
this (Stripe's `Idempotency-Key` header, AWS `ClientToken`, the IETF `Idempotency-Key` draft), so a reader knows what
it does from the name (constitution, Development Workflow: familiarity rating **high**). A type rather than
`String...` on the gateway (Effective Java Item 51, avoid long parameter lists of the same type; Item 62, avoid strings
where other types are more appropriate) means:

- `send(command, key)` cannot be confused with a future overload that takes another string;
- validation happens once, in the constructor (Item 49), before any unit of work is touched;
- the multi-part case ("booking 7, due 2027-01-10") needs no hand-made separator in application code.

**Alternatives rejected**:

- `String... keyParts` on each gateway method: varargs after `Instant at` reads badly, and an empty varargs call
  compiles.
- One `String key`: pushes the separator problem (`"a/b" + "c"` vs `"a" + "b/c"`, spec Edge Cases) onto every sender.
- `CommandKey`: the spec's working name, but boutique; no library uses it.

## R2. The identity value: a name-based UUID in a namespace of its own

**Decision**: `CommandId.keyed(Class<?> commandType, IdempotencyKey key)` computes its value as an RFC 4122 version 3
UUID over a fixed 16-byte namespace followed by the name `commandType.getName()` and the parts, each preceded by its
length:

```text
name  = utf8(commandType.getName()) 0x00 ( len(part) ':' utf8(part) )*      (len in decimal, of the UTF-8 bytes)
value = UUID.nameUUIDFromBytes(NAMESPACE_BYTES ++ name)
```

`NAMESPACE_BYTES` start with `0xFF`, a byte that never occurs in UTF-8. Saga-position values (`CommandId.of`) hash the
UTF-8 text `sagaId\0step\0type\0ordinal[\0occurrence]` with no namespace, so no keyed name can equal a saga-position
name, whatever the saga id.

**Rationale**:

- FR-001: deterministic across processes and restarts, 36 characters, the same format as today's values, so a handler
  that passes `commandId.value()` to an outside system needs no change.
- FR-002: length prefixes make the part list unambiguous; the type name is the first field, so D1 (scoped by type)
  holds.
- The format is stated in the Javadoc and pinned by a golden-value test, because application code may compute it
  (US2 scenario 2) and stored message ids depend on it: changing it later would free every retained key.

**Alternatives rejected**: version 5 (SHA-1) UUIDs: no gain for a non-secret identity, and `UUID` has no factory for
them; a readable value such as `type:key`: unbounded length, and it leaks the type name into an outside system's
idempotency key.

## R3. `CommandId` gains a `keyed` component

**Decision**: `CommandId(String sagaId, String stepName, String commandType, int ordinal, String value, boolean
sagaScoped, boolean keyed)`. The six-component constructor stays as a secondary constructor that passes `keyed =
false`, as 012 and 019 kept their old constructors. Factories:

| Factory | sagaScoped | keyed | Used by |
|---|---|---|---|
| `of(sagaId, step, type, ordinal[, occurrence])` (exists) | true | false | unkeyed send in a step |
| `unscoped(type)` (exists) | false | false | unkeyed send outside a saga |
| `keyed(Class<?> type, IdempotencyKey key)` (new) | false | true | keyed send outside a saga; application code |
| `inStep(sagaId, step, ordinal)` (new instance method) | true | true | keyed send in a step (D8) |

`inStep` returns a copy of a keyed, unscoped identity with the saga scope added and the value unchanged; it throws
`IllegalStateException` on an identity that is not keyed or is already scoped. Validation in the canonical constructor
covers all four combinations: an unscoped identity, keyed or not, has no saga id, no step and ordinal 0.

**Rationale**:

- FR-003 asks for "derived from a key" independently of "saga-scoped" (D8): two independent facts, four valid
  combinations, so two booleans are the honest model here, not a tagged class (Effective Java Item 23 is about
  combinations that are invalid, which is not the case). The component names follow the existing `sagaScoped`.
- `inStep` keeps one way to make a keyed identity and adds the scope on top (closure of operations), instead of a
  five-argument `keyed(...)` overload whose last parameter would be confusable with `of(..., String occurrence)`
  (Item 52, use overloading judiciously).
- In a step, `ordinal` stays the per-type counter the step already keeps (`CommandIds`), so diagnostics and the 015
  views still show "the n-th command of this type the step sent"; it no longer feeds the value.

**Alternatives rejected**: an `Origin` enum component (`POSITION`, `KEY`, `RANDOM`) replacing both booleans: it would
remove `sagaScoped`, which 012's failure routing, telemetry and the Postgres codec read, for no gain; a separate
`KeyedCommandId` type: handlers take one `CommandId` parameter and must not care who sent the command (US2).

## R4. Gateway surface: two keyed overloads, `reschedule`, and a key-derived handle

**Decision**: on `CommandGateway`:

- `void send(Object command, IdempotencyKey key)`
- `ScheduledCommandId schedule(Object command, Instant at, IdempotencyKey key)`
- `boolean reschedule(ScheduledCommandId id, Instant at)`
- `cancel(ScheduledCommandId)` is unchanged.

and on `ScheduledCommandId` a static factory `ScheduledCommandId.of(Class<?> commandType, IdempotencyKey key)`, whose
value is `CommandId.keyed(commandType, key).value()`. "Reschedule by key" (FR-010) is
`reschedule(ScheduledCommandId.of(type, key), at)`; "cancel by key" (FR-011) is `cancel(ScheduledCommandId.of(type,
key))`.

**Rationale**:

- One reschedule and one cancel, each taking the handle, instead of handle and by-key variants of both (Interface
  Segregation: the gateway is the interface every saga and policy holds; it grows by three methods, not five). A
  policy that only knows the key builds the handle; one that kept the handle uses it.
- The handle of a keyed schedule is a pure function of type and key, so FR-005's "same handle for every call" holds
  with no store lookup, also for a dropped duplicate (D3).
- `reschedule` also works on an unkeyed handle that `schedule` returned. That costs nothing and keeps the method's
  contract simple ("moves a pending scheduled command").

All three new methods are `default` methods that throw `UnsupportedOperationException`, like `schedule` and `cancel`
since 017, so an application's hand-written `CommandGateway` double still compiles; the runtime's gateway implements
them. (SOLID note, [LSP]: a default that throws is a substitutability break for an implementation that does not
override it. It is accepted, as in 017, because the only production implementation overrides all of them; the
contract test of the runtime's gateway and the guide say so.)

**Alternatives rejected**: `send(command, String... key)` (R1); a builder (`gateway.command(c).key(k).send()`): no
other gateway call in the codebase or in Axon's or Spring's gateways is a builder, and it adds a type for two
arguments; `rescheduleByKey(Class<?>, IdempotencyKey, Instant)`: a second path to the same action.

## R5. The message store refuses a second message: `appendIfAbsent`

**Decision**: `MessageStore` gains `Set<String> appendIfAbsent(LocalTransaction tx, List<NewMessage> entries)`: it
stores each entry whose `messageId` no retained message has, in any status, and returns the ids it did not store.
Concurrent calls with the same id end with one stored message and no exception (FR-007). `append` keeps its contract:
a duplicate id still throws `DuplicateMessageException` and rolls the unit of work back. The transport's `LogAppender`
splits a batch: entries whose `CommandId` is keyed go through `appendIfAbsent`, the rest through `append`.

**Rationale**:

- Unkeyed ids are built by the runtime (`CommandId` values, `uow:scheduled:n`, event ids); a duplicate there is a bug
  and must stay loud. Only a key, which the sender chose, may legitimately repeat.
- A separate method keeps `append`'s many callers and its contract test untouched (Open/Closed).
- The ids skipped are the information the caller needs for the diagnostic and the counter (R8), nothing more.

**Default**: throws `UnsupportedOperationException` naming the store class. A third-party store that does not implement
it fails a keyed outbox send at the call, as an outbox without commands fails an outbox send today. All shipped stores
implement it, and `MessageStoreContract` covers it (FR-014).

**Alternatives rejected**: changing `append` to skip duplicates for everyone (hides runtime bugs, changes SC-005's
"unkeyed behaves as in 0.6.1"); a `boolean exists(tx, id)` lookup followed by `append`: not atomic, so two concurrent
senders both pass the check and the second fails on the unique constraint, which in Postgres also aborts the
transaction.

## R6. Postgres: `INSERT ... ON CONFLICT (message_id) DO NOTHING RETURNING message_id`, one statement per entry

**Decision**: `PostgresMessageStore.appendIfAbsent` runs the existing insert with `ON CONFLICT (message_id) DO NOTHING
RETURNING message_id`, one execution per entry; an entry whose statement returns no row was skipped. No schema change:
`message_id` is already `UNIQUE` (`schema.sql` line 96), so no V7 migration, upgrade script or snapshot (FR-017).

**Rationale**:

- `ON CONFLICT DO NOTHING` is atomic against concurrent inserts and does not abort the transaction, unlike catching the
  unique violation today (`append` marks the transaction rollback-only).
- A concurrent second sender waits on the first sender's uncommitted row and then skips (first commits) or inserts
  (first rolls back), which is exactly "one message, neither fails".
- One execution per entry, not `executeBatch`: with pgjdbc's `reWriteBatchedInserts=true`, which hosts commonly set,
  batch update counts come back as `SUCCESS_NO_INFO` and cannot tell a skip from an insert. Keyed entries are few per
  unit of work (usually one), so the cost is a round trip each.
- The trace context, metadata, `not_before` and the `next_attempt_at` copy are written exactly as `append` writes them
  (one shared row binder).

**Payload comparison** (D3 "says the payloads differ when the store can tell"): Postgres cannot tell without reading the
stored payload back and comparing JSON, which costs a read per skip and depends on Jackson's canonical form. Not done in
021; the diagnostic omits the field. Recorded as G-021-01.

## R7. `reschedule` in the SPI and the stores

**Decision**:

- `Outbox.reschedule(String messageId, Instant notBefore)` → `boolean`, joining the active transaction like
  `Outbox.cancel`; default throws `UnsupportedOperationException`.
- `MessageStore.reschedule(LocalTransaction tx, String messageId, Instant notBefore, Instant at)` → `boolean`; default
  throws `UnsupportedOperationException`.

A message is rescheduled only when it is pending in the same sense `cancel` uses (Postgres: `status = 'UNCONSUMED'` and
not leased at `at`), and also has a due time (`not_before IS NOT NULL`) and no failed attempt (`attempts = 0`). The
store sets `not_before` and `next_attempt_at` to the new time. Anything else answers `false` and changes nothing (D4).

In the runtime, `reschedule` first looks in the current unit of work's batch: a command scheduled earlier in the same
unit of work gets its `ScheduledMessage` replaced with the new due time before the batch is stored (spec Edge Cases),
as `cancelScheduled` already removes one. Otherwise the call goes to `Outbox.reschedule` in the unit of work's
transaction. Outside a unit of work it runs in a unit of work of its own, as `cancel` does.

**Rationale**:

- `attempts = 0`: a scheduled command that failed and waits for the relay's backoff is being retried, not waiting to
  start; moving it would reset the backoff the relay chose.
- `not_before IS NOT NULL`: a keyed immediate outbox send waiting for the relay has no due time to move; delaying it is
  not what `reschedule` promises.
- A time in the past makes the command due at once (spec Edge Cases): nothing special, `next_attempt_at <= now`.

**Decorators**: `ApplicationEventPublishingOutbox` (starter) and `TransactionAwareOutbox` (spring-boot-test) forward
`reschedule` like `cancel`. The in-memory transport's outbox forwards to its `Relay`, which calls the store.
`ModulithMessageStore` refuses scheduling already (017 D5), so its `reschedule` throws like its scheduling path does.

## R8. Where a dropped duplicate is reported

**Decision**: the outbox that skipped it reports it. The in-memory transport's `LogAppender` logs
`saga.command.duplicate commandType=… commandId=… sagaId=…` at INFO through the transport's diagnostics and increments
the counter `saga_forge.command.duplicates` (attribute `saga_forge.command.type`) in `TransportInstrumentation`. The
fixture's `LoopBackTransport` writes the same diagnostic. Neither includes the payload (FR-008).

**Rationale**: only the store knows a message was already there, and the transport is the store's only caller. The
runtime learns nothing new: for `send` the call returns normally either way (D3), and for `schedule` the handle is
already determined (R4). Putting the counter on the transport's meter matches 012's `saga_forge.command.failures`.

**Alternative rejected**: returning the skipped ids to the runtime through `Outbox.store(...)`: changes a `void` SPI
method's return for a log line.

## R9. Immediate keyed sends (D5)

**Decision**: an `IN_UNIT_OF_WORK` keyed send builds the keyed identity and runs the handler with it. The "skip a repeat
within one unit of work" check moves from the instance's step records to the unit of work itself for keyed
identities: `UnitOfWork` keeps the set of keyed values handled or stored in it, consulted by `alreadyHandled` before
the step records. For a saga unit of work the step records (`StepRecord.handledCommands`) still apply as today, so a
retried attempt skips a keyed command its earlier attempt handled, exactly as with a position-based identity.

**Rationale**: a standalone unit of work (a policy calling the gateway outside a saga) has no step record, and today
`Work.alreadyHandled` answers `false` there; a per-unit-of-work set is the smallest change that gives D5 everywhere.

## R10. Keyed sends in a saga step (D8) against 012 and 015

Checked in the code:

- **012 failure routing**: `CommandFailure` carries the `CommandId`; `CommandFailureHandler` reads `sagaId` and resolves
  the sender by `stepName` (`Sender.resolve(saga, report.senderName())`). A keyed identity made with `inStep` has both,
  so a final failure reaches the sending saga unchanged. When a policy stored the message first, the stored identity is
  unscoped and no saga is told (spec Edge Cases); when two instances sent the same key, the first one's identity is
  stored and only that saga is told. Tested, not changed.
- **Handled-command record**: `StepRecord.handledCommands` holds values; a keyed value fits. Postgres stores it as text.
- **015 views**: `history` and `find` show `CommandId` through the codec; the new component appears as `keyed`.
- **Codec**: `PayloadCodec.encodeCommandId` writes `keyed`; `decodeCommandId` reads a missing `keyed` as `false`, so
  rows written by 0.6.x decode unchanged. No upgrade script: the column is JSONB.
- **Telemetry**: the command span already sets `saga_forge.step`/`saga_forge.saga.id` when `sagaScoped()`; it gains
  `saga_forge.command.keyed` (boolean).

## R11. Spring Modulith interop store honours `appendIfAbsent`

**Decision**: `ModulithMessageStore.appendIfAbsent` builds each `TargetEventPublication` first (its identifier is
assigned by `TargetEventPublication.of`, before `registry.create`), inserts the delivery record with `ON CONFLICT
(message_id) DO NOTHING` through a new package-visible `PostgresMessageStore.appendDeliveryRecordIfAbsent`, and creates
the registry publication only for the records it inserted. Both writes are in the same Spring transaction, as `append`
already does them.

**Rationale**: FR-015 prefers honouring the rule over refusing at startup; keyed outbox sends need no due time, so
nothing in Modulith's registry prevents them. Refusing would push adopters who use interop back to business-key
deduplication. Keyed `schedule` under interop still fails, as every `schedule` does there (G-017-01).

**To verify in implementation**: that `TargetEventPublication.of(...)` exposes `getIdentifier()` before `create` in
the Spring Modulith version Spring Boot 4.1 manages. If it does not, the fallback is to create the publication, and when
the record insert skips, delete it again in the same transaction with `EventPublicationRepository.deletePublications`.

**Verified (T002, 2026-12-05)**: in Spring Modulith 2.1.1 (the starter's `spring-modulith.version`),
`TargetEventPublication.of(event, target, publishedAt)` returns a `DefaultEventPublication` whose constructor assigns
`identifier = UUID.randomUUID()`; `getIdentifier()` returns it before `registry.create`. The primary path holds: the
record is inserted first with the identifier as its `external_ref`, and `registry.create` runs only when it was
inserted. The delete fallback is not needed.

## R12. Test-scope stores and the fixture

- `InMemoryMessageStore` (transport test-jar) and `PausingMessageStore` implement `appendIfAbsent` and `reschedule`
  under the store's existing lock, so a skip is atomic.
- The fixture's `LoopBackTransport` is the outbox in fixture tests and in the Spring test mode (`TransactionAwareOutbox`
  delegates to it through `InMemorySagaInfrastructure`). It keeps the set of keyed message ids it has stored, until
  `SagaFixture.reset()`, and its `ScheduledMessages` gains `reschedule`. The fixture has no retention sweep: a key stays
  used for the whole test, which is the retention behaviour a test wants.
- Keyed values do not depend on the fixture's counters, so a keyed `CommandId` is the same before and after `reset()`
  (FR-018, US4 scenario 3).
- No new fixture assertion type: tests count `recordedCommands()` / `EventResult.commands()` and read
  `RecordedCommand.commandId()`. A `Then.expectCommandDropped(...)` was considered and left out until a test needs it
  (constitution: no abstraction without a caller).

## R13. Property 51

Added to `.kiro/specs/saga-forge-framework/design.md` after Property 50:

> **Property 51: A keyed command is stored once while retained.** For any command type `T` and idempotency key `k`, and
> any sequence of `send(c, k)` and `schedule(c, at, k)` calls with commands of type `T`, sequential or concurrent, in
> any units of work that commit: the message store holds at most one message with id `CommandId.keyed(T, k).value()`
> while that message is retained, its handler runs at most once per delivery that consumes it, and every handling sees
> a `CommandId` whose `value()` is `CommandId.keyed(T, k).value()`.

Tested as a jqwik property (`KeyedCommandProperty51Test`, transport module) over the in-memory transport (sequences of keyed sends, schedules,
reschedules, cancels and redeliveries) and as a contract case in `MessageStoreContract` for every store.

## R14. Gaps recorded when the feature closes

- G-021-01: no store reports whether a dropped duplicate's payload differed (R6).
- G-021-02: a keyed `IN_UNIT_OF_WORK` command is deduplicated only within one unit of work; across units of work the
  handler deduplicates through its `CommandId` (D5).
- G-021-03: a key is free again once the retention sweep removed its message (D2); there is no key table.
- G-021-04: the Kafka transport, when built, must carry the keyed identity as message key or header.
- G-021-05: a concurrent second sender waits on the first sender's uncommitted row in Postgres until it commits.
- G-020-09 narrowed: keyed identities survive `reset()`; position-based ones still restart.
