---

description: "Task list for 021-sender-command-identity"
---

# Tasks: Sender-Supplied Command Identity

**Input**: Design documents from `/specs/021-sender-command-identity/`

**Prerequisites**: [plan.md](plan.md), [spec.md](spec.md), [research.md](research.md), [data-model.md](data-model.md),
[contracts/](contracts/), [quickstart.md](quickstart.md)

**Tests**: included. Every story has an independent test, the contracts list the cases, and AGENTS.md asks for a test
with every new method, written with its first caller. Write each test task before the implementation task it covers
and see it fail first.

**Organization**: the tasks run in this order.
1. Setup: confirm the build and settle the one open check from research R11.
2. Foundational: the core value types, the SPI defaults, the `appendIfAbsent` contract and its three stores, and the
   codec. Every story stores or reads a keyed identity.
3. The stories in spec order:
   - US1, a redelivered policy sends once (transport split, runtime keyed `send` outside a saga, Modulith);
   - US2, one idempotency path (immediate keyed sends, in-step identity, 012 routing);
   - US3, schedule once, move it, withdraw it (keyed `schedule`, `reschedule` end to end);
   - US4, the fixture and the Spring test mode.
4. Property 51, docs and register, then verification.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: can run in parallel (different files, no dependency on an unfinished task)
- **[Story]**: the user story from spec.md (US1 to US4)

## Path Conventions

| Abbreviation | Path |
|---|---|
| `core…` | `saga-forge-core/src/main/java/io/github/gkosharovdev/sagaforge/core` |
| `core-test…` | `saga-forge-core/src/test/java/io/github/gkosharovdev/sagaforge/core` |
| `rt…` | `saga-forge-runtime/src/main/java/io/github/gkosharovdev/sagaforge/runtime` |
| `rt-test…` | `saga-forge-runtime/src/test/java/io/github/gkosharovdev/sagaforge/runtime` |
| `tr…` | `saga-forge-transport-inmemory/src/main/java/io/github/gkosharovdev/sagaforge/transport/inmemory` |
| `tr-test…` | `saga-forge-transport-inmemory/src/test/java/io/github/gkosharovdev/sagaforge/transport/inmemory` |
| `pg…` | `saga-forge-storage-postgres/src/main/java/io/github/gkosharovdev/sagaforge/storage/postgres` |
| `pg-test…` | `saga-forge-storage-postgres/src/test/java/io/github/gkosharovdev/sagaforge/storage/postgres` |
| `st…` | `saga-forge-spring-boot-starter/src/main/java/io/github/gkosharovdev/sagaforge/spring` |
| `st-test…` | `saga-forge-spring-boot-starter/src/test/java/io/github/gkosharovdev/sagaforge/spring` |
| `sbt…` | `saga-forge-spring-boot-test/src/main/java/io/github/gkosharovdev/sagaforge/spring/test` |
| `fx…` | `saga-forge-test/src/main/java/io/github/gkosharovdev/sagaforge/test` |
| `fx-test…` | `saga-forge-test/src/test/java/io/github/gkosharovdev/sagaforge/test` |
| `ex-spring…` | `saga-forge-example-spring/src` |

---

## Phase 1: Setup

**Purpose**: a green starting point and the one design fact research left open.

- [X] T001 Build the branch once with `mvn -q -DskipTests install` from the repo root and run `mvn -pl saga-forge-core,saga-forge-runtime,saga-forge-transport-inmemory test` to record the passing baseline (test counts) in `specs/021-sender-command-identity/quickstart.md` under a new "Baseline" note
- [X] T002 [P] Verify research R11 against the Spring Modulith version the starter resolves: read `TargetEventPublication.of(...)` and `getIdentifier()` in the Modulith jar from `mvn -pl saga-forge-spring-boot-starter dependency:tree`, and record in `specs/021-sender-command-identity/research.md` R11 whether the identifier exists before `registry.create` (primary path) or the delete fallback is needed

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: the keyed identity and an atomic "append if absent" in every shipped store. No story starts before this
phase ends.

### Tests (write first)

- [X] T003 [P] Write `core-test…/command/IdempotencyKeyTest.java`: the table in `contracts/gateway-and-identity.md` "IdempotencyKey" (one part, two parts not equal to the joined part, blank/null/empty rejected, 17 parts and a 1,025-character part rejected, defensive copy of a mutable list, `toString` joined with `/`)
- [X] T004 [P] Write `core-test…/command/KeyedCommandIdTest.java`: guarantees 1 to 5 of `contracts/gateway-and-identity.md` "CommandId" — golden values for three fixed (type, key) inputs, determinism, type scoping, `("a/b","c")` ≠ `("a","b/c")`, `inStep` keeps the value and sets both flags, `inStep` on unkeyed or scoped identities throws `IllegalStateException`, no keyed value equals `CommandId.of(...)` for a saga id chosen to mimic the keyed name; the canonical constructor's four valid combinations and the invalid ones (unscoped with a saga id, scoped with ordinal 0); the six-argument constructor gives `keyed == false`
- [X] T005 [P] Write `core-test…/command/ScheduledCommandIdTest.java` case: `ScheduledCommandId.of(type, key).value()` equals `CommandId.keyed(type, key).value()` (add to the existing test class if one exists, else create it)
- [X] T006 Add contract cases A1 to A9 of `contracts/message-store-append-if-absent.md` to `tr-test…/support/MessageStoreContract.java` (A6/A7 as two transactions on two threads through the contract's transaction factory; add a factory hook if the contract lacks one)

### Implementation

- [X] T007 [P] Create `core…/command/IdempotencyKey.java` per data-model.md (record, `of(String first, String... more)`, validation messages naming the rule and the part number, Javadoc saying keys are not secret and end up in the store, logs and telemetry)
- [X] T008 Change `core…/command/CommandId.java`: add component `boolean keyed`, the six-argument secondary constructor, `keyed(Class<?>, IdempotencyKey)` (research R2: `0xFF`-led 16-byte namespace, type name, `0x00`, length-prefixed parts, `UUID.nameUUIDFromBytes`), `inStep(sagaId, stepName, ordinal)`, constructor validation of the four combinations; document the value format in the Javadoc as stable
- [X] T009 [P] Add `ScheduledCommandId.of(Class<?>, IdempotencyKey)` to `core…/command/ScheduledCommandId.java`
- [X] T010 [P] Add the default methods `send(Object, IdempotencyKey)`, `schedule(Object, Instant, IdempotencyKey)` and `reschedule(ScheduledCommandId, Instant)` to `core…/command/CommandGateway.java`, each throwing `UnsupportedOperationException` like `schedule`/`cancel`; Javadoc per `contracts/gateway-and-identity.md` (behaviour tables, "cancel by key" idiom, the retention window)
- [X] T011 [P] Add default `boolean reschedule(String messageId, Instant notBefore)` to `core…/spi/Outbox.java` (throws `UnsupportedOperationException`, like `cancel`)
- [X] T012 [P] Add defaults `Set<String> appendIfAbsent(LocalTransaction, List<NewMessage>)` and `boolean reschedule(LocalTransaction, String, Instant, Instant)` to `core…/spi/store/MessageStore.java`, both throwing `UnsupportedOperationException` naming the store class; Javadoc states atomicity, "any status", the returned ids and that `append` is unchanged
- [X] T013 [P] Implement `appendIfAbsent` in `tr-test…/support/InMemoryMessageStore.java` and `tr-test…/support/PausingMessageStore.java` under the existing lock, with the same stored fields as `append`; make `InMemoryMessageStoreTest` pass A1 to A9
- [X] T014 Implement `appendIfAbsent` in `pg…/PostgresMessageStore.java`: extract the row binder `append` uses into one private method, run `INSERT ... ON CONFLICT (message_id) DO NOTHING RETURNING message_id` once per entry, collect entries with no row as skipped; SQL errors mark the transaction rollback-only and throw `UncheckedSqlException`; add package-visible `appendDeliveryRecordIfAbsent(tx, entry, externalRef)` beside `appendDeliveryRecord` (research R11)
- [X] T015 Make `PostgresMessageStoreContainerTest` in `pg-test…/PostgresMessageStoreContainerTest.java` pass A1 to A9 (A6/A7 on two real connections) with `mvn -Pcontainer-tests -pl saga-forge-storage-postgres -am verify -Dtest=PostgresMessageStoreContainerTest -Dsurefire.failIfNoSpecifiedTests=false`
- [X] T016 [P] Change `pg…/PayloadCodec.java`: `encodeCommandId` writes `keyed`; `decodeCommandId` reads a missing `keyed` as `false`; add a codec test in `pg-test…/PayloadCodecTest.java` (or the existing codec test class) for a keyed in-step id, a keyed unscoped id and a 0.6.x JSON without `keyed`

**Checkpoint**: core compiles with the new API, all three stores pass A1 to A9, old rows decode.

---

## Phase 3: User Story 1 - A redelivered policy sends its command once (Priority: P1) 🎯 MVP

**Goal**: a keyed outbox send outside a saga stores one message however often the sender runs, sequentially or
concurrently, while the message is retained.

**Independent Test**: a listener that sends a keyed outbox command and throws, redelivered three times, leaves one
stored message and one handling (spec US1).

### Tests (write first)

- [X] T017 [P] [US1] Write `tr-test…/KeyedCommandTransportTest.java` US1 cases over `InMemoryTransport` with the runtime: (1) three sequential keyed sends of an outbox command in three units of work → one stored message, one handling, two `saga.command.duplicate` diagnostics and `saga_forge.command.duplicates` = 2 (in-memory OpenTelemetry metric reader as in existing transport telemetry tests); (2) two concurrent senders → one message, no failure; (3) resend after consumption within retention → nothing stored; (4) resend after `purgeConsumed` → stored and handled again; (5) the sender's unit of work rolls back → nothing stored, a later send stores it
- [X] T018 [P] [US1] Write the runtime-level test `rt-test…/KeyedCommandGatewayTest.java` US1 cases with the runtime's in-memory doubles: keyed outbox send outside a saga records an `OutgoingCommand` whose `CommandId` is `CommandId.keyed(type, key)`; `key == null` → `IllegalArgumentException` and the unit of work rolled back; an outbox without command support fails as the unkeyed send does

### Implementation

- [X] T019 [US1] Implement `send(Object, IdempotencyKey)` in `rt…/internal/EngineCommandGateway.java` for the outbox path outside a saga: validate the key, build `CommandId.keyed(command.getClass(), key)`, then the existing outbox branch (`recordOutboxCommand`, `commandHandled`); reuse the unkeyed send's error handling (rollback-only, `unitOfWork.failed`); outside any unit of work run it in a unit of work of its own as `send(command)` does
- [X] T020 [US1] Change `tr…/internal/LogAppender.java` to split a batch: entries whose `CommandId` is keyed go through `MessageStore.appendIfAbsent`, the rest through `append` (contract "The appender's split"); for each skipped id write `saga.command.duplicate` (`commandType`, `commandId`, `sagaId` when saga-scoped, no payload) through the transport's diagnostics
- [X] T021 [P] [US1] Add counter `saga_forge.command.duplicates` (attribute `saga_forge.command.type`) to `tr…/internal/TransportInstrumentation.java` and increment it from `LogAppender` for each skipped id
- [X] T022 [US1] Implement `appendIfAbsent` in `st…/modulith/ModulithMessageStore.java` per research R11 (the path T002 confirmed): build the publication, insert the delivery record through `PostgresMessageStore.appendDeliveryRecordIfAbsent`, create the registry publication only for inserted records; keep the due-time refusal for scheduled entries
- [X] T023 [US1] Add a keyed-send case to the Modulith interop container suite in `st-test…` (the class that runs `TransportAcceptanceSuite` under interop): three keyed sends → one publication, one delivery record, one handling

**Checkpoint**: SC-001 holds on the in-memory transport and Postgres; the MVP is shippable.

---

## Phase 4: User Story 2 - A handler has one idempotency path (Priority: P1)

**Goal**: the handler sees the key-derived `CommandId` value whoever sent the command and however often it is
delivered, including immediate commands and keyed sends from a saga step.

**Independent Test**: a keyed command sent from outside a saga and redelivered shows the same `CommandId` value on each
run, equal to `CommandId.keyed(type, key).value()` (spec US2).

### Tests (write first)

- [X] T024 [P] [US2] Add US2 cases to `tr-test…/KeyedCommandTransportTest.java`: a keyed outbox command whose handler fails once (`TransientFailure`) and is retried by the relay sees the same `CommandId` value both times; the value equals `CommandId.keyed(type, key).value()` computed in the test; after a transport restart over the same store, still the same
- [X] T025 [P] [US2] Add US2 cases to `rt-test…/KeyedCommandGatewayTest.java`: a keyed `IN_UNIT_OF_WORK` send runs its handler at once with the keyed identity; a second identical keyed send in the same unit of work is skipped with `saga.command.skipped keyed=true`; in separate units of work it runs each time with the same value (D5); a keyed send from a saga step gets `sagaScoped && keyed`, the step's name and saga id, the step's next ordinal for the type, and the keyed value; a retried attempt of that step skips the command its earlier attempt handled
- [X] T026 [P] [US2] Add a 012 case to the existing outbox command failure feedback tests in `rt-test…` (the class covering `CommandFailureHandler`, e.g. `OutboxCommandFailureFeedbackTest`): a saga step's keyed outbox command fails `FINAL` → the saga compensates with a `COMMAND_FAILED` trigger naming the command type; a policy-first keyed message with the same key that fails → no saga is told (`saga.command.failure.ignored`)

### Implementation

- [X] T027 [US2] Split `nextOrdinal(Class<?>)` out of `rt…/internal/CommandIds.java` (the per-type counter), keep `next(...)` using it; expose it through `rt…/internal/BoundUnitOfWork.java` and `rt…/internal/UnitOfWork.java`
- [X] T028 [US2] In `rt…/internal/UnitOfWork.java` keep a set of keyed values handled or stored in this unit of work; `alreadyHandled(id)` checks it first for keyed ids, then the work's step records; `commandHandled(id)` adds keyed values to it (research R9)
- [X] T029 [US2] Complete `send(Object, IdempotencyKey)` in `rt…/internal/EngineCommandGateway.java`: inside a saga step build `CommandId.keyed(type, key).inStep(sagaId, step, nextOrdinal(type))`; the `IN_UNIT_OF_WORK` branch (`alreadyHandled` → skip, else `intercept` and `commandHandled`); share one private method with `send(Object)` that takes the already-built `CommandId`
- [X] T030 [P] [US2] Add `keyed` to `commandSkipped` in `rt…/internal/Diagnostics.java` and the span attribute `saga_forge.command.keyed` in `rt…/internal/SagaInstrumentation.java`, set in `EngineCommandGateway.commandSpan`

**Checkpoint**: SC-003 holds; 012 behaviour unchanged for keyed in-step commands.

---

## Phase 5: User Story 3 - Schedule once, move it, withdraw it (Priority: P1)

**Goal**: a keyed scheduled command is stored once, returns the same handle each time, can be rescheduled while
pending, and can be cancelled by key.

**Independent Test**: schedule a keyed command three times, reschedule it, and see it run once at the new time; cancel
another by key and see it never run (spec US3).

### Tests (write first)

- [X] T031 [US3] Add contract cases R1 to R6 of `contracts/message-store-append-if-absent.md` to `tr-test…/support/MessageStoreContract.java`
- [X] T032 [P] [US3] Add US3 cases to `tr-test…/KeyedCommandTransportTest.java` with a controllable clock: (1) three keyed `schedule` calls → one message, three equal handles, one handling when due; (2) reschedule to a later time → not run at the old time, run once at the new; (3) cancel by `ScheduledCommandId.of(type, key)` → never run, a later keyed `schedule` stores nothing; (4) reschedule/cancel after it ran → `false`; (5) a keyed `send` then keyed `schedule` of the same type and key → one message (spec Edge Cases); (6) reschedule to a past time → due at once
- [X] T033 [P] [US3] Add US3 cases to `rt-test…/KeyedCommandGatewayTest.java` over `rt-test…/support/SchedulingOutbox.java`: keyed `schedule` uses the keyed value as message id and returns it as the handle; inside a step the scheduled `CommandId` is in-step keyed; `reschedule` of a command scheduled earlier in the same unit of work rewrites the batch entry and returns `true`; otherwise it calls `Outbox.reschedule`; `reschedule` outside a unit of work runs in one of its own; null arguments throw `IllegalArgumentException`

### Implementation

- [X] T034 [US3] Implement `schedule(Object, Instant, IdempotencyKey)` in `rt…/internal/EngineCommandGateway.java`: same checks as `schedule(command, at)`; `CommandId` as in T029; message id = the keyed value; return `new ScheduledCommandId(messageId)`; share a private method with the unkeyed `schedule` that takes the id and message id
- [X] T035 [US3] Add `rescheduleScheduled(String messageId, Instant at)` to `rt…/internal/BoundUnitOfWork.java`/`rt…/internal/UnitOfWork.java` (replace the matching `ScheduledMessage` in the batch with the new due time, return whether one matched) and implement `reschedule(ScheduledCommandId, Instant)` in `rt…/internal/EngineCommandGateway.java`: batch first, else `outbox.reschedule(id.value(), at)` in the unit of work's transaction, outside a unit of work in one of its own (mirror `cancel`); require a scheduling outbox as `cancel` does
- [X] T036 [P] [US3] Implement `reschedule` in `rt-test…/support/SchedulingOutbox.java` (test double) so T033 runs
- [X] T037 [US3] Implement `MessageStore.reschedule` in `tr-test…/support/InMemoryMessageStore.java` and `tr-test…/support/PausingMessageStore.java` (pending, not leased at `at`, has a due time, `attempts == 0`; set due time and next attempt time) and make `InMemoryMessageStoreTest` pass R1 to R6
- [X] T038 [US3] Implement `reschedule` in `pg…/PostgresMessageStore.java` with the `UPDATE` in the contract's "Postgres" section and make `PostgresMessageStoreContainerTest` pass R1 to R6
- [X] T039 [US3] Implement `Outbox.reschedule` in `tr…/InMemoryTransport.java`'s outbox and `tr…/internal/Relay.java` (`store.reschedule(tx, messageId, notBefore, clock.instant())` in the active transaction, as `cancel` does)
- [X] T040 [P] [US3] Forward `reschedule` in `st…/events/ApplicationEventPublishingOutbox.java` and `sbt…/TransactionAwareOutbox.java` like `cancel`; add a forwarding case to each module's existing outbox decorator test
- [X] T041 [P] [US3] Make `ModulithMessageStore.reschedule` in `st…/modulith/ModulithMessageStore.java` throw `UnsupportedOperationException` with the text of its due-time refusal, and cover it in its unit test

**Checkpoint**: SC-002 holds on the in-memory transport and Postgres.

---

## Phase 6: User Story 4 - The same behaviour in tests (Priority: P2)

**Goal**: the saga test fixture and the Spring context test mode give the same drop, reschedule and cancel behaviour,
and keyed identities survive `reset()`.

**Independent Test**: in a fixture test and a Spring context test, redeliver a policy that sends and schedules keyed
commands and see one recorded command and one scheduled command (spec US4).

### Tests (write first)

- [X] T042 [P] [US4] Write `fx-test…/KeyedCommandFixtureTest.java` with cases F1 to F7 of `contracts/fixture-and-spring-test.md` (record-and-answer and `handlers(...)` modes; F7 with `outboxCommandAttempts(1)`)
- [X] T043 [P] [US4] Write `ex-spring…/test/java/.../KeyedPolicyContextTest.java` in `saga-forge-example-spring` with cases S1 and S2 under `@AutoConfigureSagaForgeTest`, no database

### Implementation

- [X] T044 [US4] In `fx…/LoopBackTransport.java` keep the set of keyed message ids stored since the last `reset()`; skip a keyed outbox command or scheduled command whose id is in it and write `saga.command.duplicate`; clear the set in the fixture's reset path; implement `Outbox.reschedule` by delegating to `ScheduledMessages`
- [X] T045 [P] [US4] Add `reschedule(String messageId, Instant at)` to `fx…/ScheduledMessages.java` (only a pending entry; returns whether it moved it)
- [X] T046 [US4] Add the example policy in `ex-spring…/main/java/...` (an `@ApplicationModuleListener` or `@TransactionalEventListener` bean that sends a keyed outbox command and schedules a keyed reminder, with no business-key deduplication code), wired so T043 exercises it; keep `saga-forge-example-spring` consistent with `saga-forge-example` (AGENTS.md)

**Checkpoint**: SC-001 and SC-002 hold in both in-memory test setups; FR-018, FR-019 done.

---

## Phase 7: Polish & Cross-Cutting Concerns

- [X] T047 Add Property 51 (research R13) after Property 50 in `.kiro/specs/saga-forge-framework/design.md`
- [X] T048 Write `tr-test…/KeyedCommandProperty51Test.java` (jqwik): random sequences of keyed sends, schedules, reschedules, cancels, relay redeliveries and retention sweeps over one or two keys and two command types; assert Property 51 (at most one stored message per keyed id while retained, handled at most once, every handling sees the keyed value)
- [X] T049 [P] Write the guide recipe "Sending a command from a policy" as a new page in `docs/guide/` (keyed `send` and `schedule`, choosing a key, `reschedule`/`cancel` by key, the retention window and how to lengthen it, immediate commands deduplicate in the handler), with snippets copied from T046's compiling code naming their source file; link it from `mkdocs.yml` nav and the guide index
- [X] T050 [P] Update `docs/guide/limitations.md` with G-021-01 to G-021-05 in consumer wording, and the commands/idempotency page of `docs/guide/` that shows `commandId.value()` as the idempotency key to mention keyed sends
- [X] T051 [P] Update `docs/agents/saga-forge/SKILL.md` and `docs/agents/AGENTS-snippet.md` (keyed sends, `IdempotencyKey`, `reschedule`), then run `docs/guide/build-llms-full.sh`
- [X] T052 [P] Add a "Command identity" paragraph to `docs/architecture.md` (position-derived, key-derived, random; the store's at-most-once-while-retained rule)
- [X] T053 [P] Record in `.specify/memory/memory.md`: a "Sender-supplied command identity (021)" section with G-021-01 to G-021-05 (research R14); mark G-ADOPT-06 and G-ADOPT-09 closed by 021; narrow G-020-09 (keyed identities survive `reset()`); update `.specify/memory/roadmap.md` 021 row to implemented
- [X] T054 [P] Add a "Sender-supplied command identity (021)" entry to `CHANGELOG.md` under the unreleased 0.7.0 section, and a status line plus a "Known Gaps" bullet for 021 to `AGENTS.md`
- [X] T055 Run `mvn spotless:apply`, then `mvn -Pcontainer-tests verify` from the repo root; confirm no existing test changed its expected identities (SC-005) and that `SchemaSnapshotTest` and `released-migrations.sha256` are untouched (FR-017); record the test counts in `AGENTS.md`'s status line
- [X] T056 Run `mvn -P release -Dgpg.skip -DskipTests install` (Javadoc: no `<h3>` in type comments, no `@throws` on record comments) and the quickstart's manual SC-004 check against the guide recipe and T046's policy

---

## Dependencies & Execution Order

### Phase dependencies

- Setup (T001, T002) → Foundational (T003 to T016) → stories.
- US1 (T017 to T023) needs Foundational. T022/T023 need T002 and T014.
- US2 (T024 to T030) needs US1's T019 (it extends the same `send` method) and T020 for the transport cases.
- US3 (T031 to T041) needs Foundational and T029's shared identity construction; its store work (T037, T038) is
  independent of US1/US2.
- US4 (T042 to T046) needs US1 to US3 in the runtime (the fixture runs the shipped runtime).
- Polish needs all stories; T048 needs US1 to US3; T049 needs T046.

### Within each phase

- Tests before implementation; see them fail first.
- Core types (T007 to T009) before the gateway and SPI defaults (T010 to T012), before the stores (T013 to T016).
- `EngineCommandGateway` tasks (T019, T029, T034, T035) touch one file: run them in order, never in parallel.
- `MessageStoreContract` tasks (T006, T031) touch one file: in order.

### Parallel opportunities

- Phase 2 tests: T003, T004, T005 together; then T007, T009, T010, T011, T012 together after T008 lands (T009, T010
  use `CommandId.keyed`); T013 and T016 beside T014.
- US1: T017 and T018 together; T021 beside T020.
- US2: T024, T025, T026 together; T030 beside T027/T028.
- US3: T032, T033 together; T036, T040, T041 beside the runtime work; T037 and T038 in parallel.
- US4: T042, T043 together; T045 beside T044.
- Polish: T049 to T054 together.

## Parallel Example: Phase 2

```text
Task: "T003 IdempotencyKeyTest in core-test…/command/IdempotencyKeyTest.java"
Task: "T004 KeyedCommandIdTest in core-test…/command/KeyedCommandIdTest.java"
Task: "T005 ScheduledCommandIdTest in core-test…/command/ScheduledCommandIdTest.java"
```

## Parallel Example: User Story 3

```text
Task: "T037 InMemoryMessageStore/PausingMessageStore reschedule in tr-test…/support/"
Task: "T038 PostgresMessageStore reschedule in pg…/PostgresMessageStore.java"
Task: "T040 forward reschedule in st…/events/ApplicationEventPublishingOutbox.java and sbt…/TransactionAwareOutbox.java"
```

## Implementation Strategy

### MVP first (User Story 1)

1. Phases 1 and 2.
2. Phase 3 (US1).
3. Stop and validate: quickstart steps 1, 3 (US1 cases) and 4 (A1 to A9). A redelivered policy now sends once; this
   alone removes adopters' duplicate side effects for outbox commands.

### Incremental delivery

1. US1 → keyed outbox sends deduplicated.
2. US2 → one idempotency path, immediate commands and saga steps.
3. US3 → keyed scheduling, reschedule, cancel by key; removes the stale-due-time convention.
4. US4 → fixture and Spring test mode; then Polish (Property 51, docs, register, full build).

Commit only when asked; run only the targeted suites while working and the whole build in T055.
