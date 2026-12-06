---

description: "Task list for 023-message-operations"
---

# Tasks: Message Operations

**Input**: Design documents from `/specs/023-message-operations/`

**Prerequisites**: [plan.md](plan.md), [spec.md](spec.md), [research.md](research.md), [data-model.md](data-model.md),
[contracts/](contracts/), [quickstart.md](quickstart.md)

**Tests**: included. Every story has an independent test, the contracts list the cases, and AGENTS.md asks for a test
with every new abstraction, written with its first caller. Write each test task before the implementation task it
covers and see it fail first.

**Organization**: the tasks run in this order.
1. Setup: branch, green baseline, the design skills.
2. Foundational: the core operator types, the `StoredMessage`/`MessageQuery` additions, the SPI defaults and the
   Postgres V8 columns. Every story reads or writes them.
3. The stories in spec order:
   - US1, see which messages wait (listing in transport, Postgres, endpoint reads);
   - US2, redeliver after a fix (sender reaction from runtime to store, redelivery, endpoint write);
   - US3, discard a message that must never run (discard, keyed revival guard, endpoint action);
   - US4, writes protected and audited (access model, logs, counter);
   - US5, the fixture and Spring test mode.
4. Property 54, docs, register, then verification.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: can run in parallel (different files, no dependency on an unfinished task)
- **[Story]**: the user story from spec.md (US1 to US5)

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
| `pg-res…` | `saga-forge-storage-postgres/src/main/resources/io/github/gkosharovdev/sagaforge/storage/postgres` |
| `pg-test…` | `saga-forge-storage-postgres/src/test/java/io/github/gkosharovdev/sagaforge/storage/postgres` |
| `st…` | `saga-forge-spring-boot-starter/src/main/java/io/github/gkosharovdev/sagaforge/spring` |
| `st-res…` | `saga-forge-spring-boot-starter/src/main/resources` |
| `st-test…` | `saga-forge-spring-boot-starter/src/test/java/io/github/gkosharovdev/sagaforge/spring` |
| `sbt-test…` | `saga-forge-spring-boot-test/src/test/java/io/github/gkosharovdev/sagaforge/spring/test` |
| `fx…` | `saga-forge-test/src/main/java/io/github/gkosharovdev/sagaforge/test` |
| `fx-test…` | `saga-forge-test/src/test/java/io/github/gkosharovdev/sagaforge/test` |
| `ex-spring-test…` | `saga-forge-example-spring/src/test/java/io/github/gkosharovdev/sagaforge/example/spring` |

---

## Phase 1: Setup

**Purpose**: a green baseline and the design review skills.

- [X] T001 Create branch `023-message-operations` from `master`, run `mvn -q verify` once and note the test count in
  `specs/023-message-operations/quickstart.md` under a "Baseline" line
- [X] T002 Propose loading the `effective-java`, `clean-code-java` and `solid-design-review` skills (AGENTS.md) and,
  once loaded, re-read [data-model.md](data-model.md#design-review) against them; record any change in
  `specs/023-message-operations/data-model.md`

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: the types and columns every story uses. No story starts before this phase is green.

- [X] T003 [P] Write `core-test…/operations/OperatorActionTest.java`: `of(kind, request, at)` copies operator and
  reason; null kind/at and blank or too long operator/reason are refused (limits from `OperatorRequest`)
- [X] T004 [P] Implement `core…/operations/OperatorActionKind.java` (`REDELIVERED`, `DISCARDED`) and
  `core…/operations/OperatorAction.java` (record per data-model.md, factory `of`)
- [X] T005 [P] Write `core-test…/operations/MessageOperationResultTest.java`: `Applied` needs a message; `NotApplied`
  `actualStatus` null iff `NOT_FOUND`/`NOT_SUPPORTED`, `sagaId` present iff `SENDER_REACTED`/`SENDER_REACTION_UNKNOWN`;
  `applied()`
- [X] T006 [P] Implement `core…/operations/MessageRejection.java` and `core…/operations/MessageOperationResult.java`
  (sealed, records `Applied`, `NotApplied`) per [data-model.md](data-model.md)
- [X] T007 [P] Write `core-test…/operations/MessageCursorTest.java` and `MessageListingTest.java`: token round trip,
  foreign or malformed token refused; listing defaults (statuses `{SET_ASIDE}`, limit 50), limit 1–500, saga pair
  both-or-neither, `toQuery()` maps every filter and the cursor to `afterPosition`
- [X] T008 [P] Implement `core…/operations/MessageCursor.java`, `MessageListing.java` (with `Builder`) and
  `MessagePage.java` (list copied, `next` present iff full)
- [X] T009 [P] Implement `core…/spi/CommandFailureReaction.java` (`SENDER_REACTED`, `IGNORED`, `ANNOUNCED`, `UNKNOWN`,
  Javadoc per [contracts/command-failure-reaction.md](contracts/command-failure-reaction.md))
- [X] T010 Extend `core…/spi/store/StoredMessage.java` with `setAsideAt`, `senderReaction`, `operatorAction` (appended
  components, a compatibility constructor for the 019 shape giving nulls) and `core…/spi/store/MessageQuery.java` with
  `kind` and `afterPosition` (builder methods, `matches`, compatibility constructor); update their tests in
  `core-test…/spi/store/`
- [X] T011 Implement `core…/operations/MessageOperations.java` per
  [contracts/message-operations-api.md](contracts/message-operations-api.md) and add the three defaulted methods to
  `core…/spi/store/MessageStore.java` and the `receiveFailure` overload to `core…/spi/CommandReceiver.java` per
  [contracts/message-store-spi.md](contracts/message-store-spi.md) and
  [contracts/command-failure-reaction.md](contracts/command-failure-reaction.md); test the defaults in
  `core-test…/spi/store/MessageStoreDefaultsTest.java` and `core-test…/spi/CommandReceiverDefaultsTest.java` (the new
  overload passes `UNKNOWN` to the 012 method; the writes throw `UnsupportedOperationException`)
- [X] T012 Add `pg-res…/migration/V8__message_operations.sql` (six columns, three CHECKs per data-model.md), the same
  columns in `pg-res…/schema.sql`, `pg-res…/schema-upgrade-023.sql`; regenerate `pg-res…/schema-levels/V8.json` with
  `SchemaSnapshotTest -Dsaga-forge.write-snapshots=true`; add `pg-test…/SchemaUpgrade023Test.java` (upgrade script and
  migration give the V8 schema; existing rows stay valid) and extend `MigrationEquivalenceTest`/`PostgresSchema.versions()`
  in `pg…/PostgresSchema.java`
- [X] T013 Read and write the new columns in `pg…/PostgresMessageStore.java` (`COLUMNS`, row mapping; `kind` and
  `afterPosition` in `query`) and in `tr-test…/support/InMemoryMessageStore.java`; run
  `mvn -pl saga-forge-core,saga-forge-transport-inmemory,saga-forge-storage-postgres -am verify` green

**Checkpoint**: core types, SPI defaults and V8 in place; existing behaviour unchanged.

---

## Phase 3: User Story 1 - See which messages wait for an operator (Priority: P1) 🎯 MVP

**Goal**: list set-aside messages (filtered, paged, with reason, attempts, last failure, saga and latest action) and
read one with its payload, in Java and over Actuator, with read access only.

**Independent Test**: set a command aside by making its handler throw until `max-attempts`; read
`GET /actuator/sagamessages` with read access only; the message appears with its reason, attempts, last failure and
saga id.

### Tests for User Story 1

- [X] T014 [P] [US1] Add listing cases to `tr-test…/support/MessageStoreContract.java`: `kind` filter;
  `afterPosition` paging returns each row once while rows change status between pages; `setAside` stores
  `setAsideAt`; a single message by id comes with its payload, an unreadable one as its stored text
- [X] T015 [P] [US1] Write `tr-test…/MessageOperationsListingTest.java`: `MessageStoreQueries.list` defaults to
  set-aside, applies each filter, returns `next` only for a full page, `find` with payload and empty for an unknown id
- [X] T016 [P] [US1] Write `st-test…/actuator/SagaMessagesEndpointReadTest.java` (`ApplicationContextRunner`, G-008-04):
  list JSON shape per [contracts/actuator-endpoint.md](contracts/actuator-endpoint.md), 400 for bad parameters, 404
  for an unknown id, 503 with no `MessageOperations` bean

### Implementation for User Story 1

- [X] T017 [US1] Store `setAsideAt = failure.at()` on every set-aside in `tr-test…/support/InMemoryMessageStore.java`
  and `pg…/PostgresMessageStore.java`; return unreadable payloads as stored text from a by-id query
- [X] T018 [US1] Make `tr…/MessageStoreQueries.java` implement `MessageOperations` for `list` and `find` (writes come in
  US2/US3; until then they answer `NotApplied(NOT_SUPPORTED)`); expose it from `tr…/InMemoryTransport.java#queries()`
- [X] T019 [US1] Register a `MessageOperations` bean from `InMemoryTransportConfiguration.java` in `st…/transport/`
  (backs off for an application bean; none under Modulith interop)
- [X] T020 [US1] Implement `st…/actuator/SagaMessagesEndpoint.java` (`@Endpoint(id = "sagamessages", defaultAccess =
  READ_ONLY)`, read operations `list` and `view`, 503 answer) and `st…/actuator/SagaMessagesEndpointConfiguration.java`;
  add it to `st-res…/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
- [X] T021 [US1] Run the US1 tests, the Postgres contract with `-Pcontainer-tests`
  (`pg-test…/PostgresMessageStoreContainerTest.java`), and `ActuatorTest` unchanged

**Checkpoint**: operators can see set-aside messages over Actuator; SQL is no longer needed to read them.

---

## Phase 4: User Story 2 - Redeliver a message after the cause is fixed (Priority: P1)

**Goal**: redeliver one set-aside message with an operator request; due at once, fresh attempts, relay woken,
operator recorded; refused for a saga-scoped command whose sender reacted (FR-008).

**Independent Test**: set a non-saga outbox command aside, fix the handler, `POST
/actuator/sagamessages/{id}/redeliver` with write access and a principal; the handler runs exactly once and the
listing shows the operator.

### Tests for User Story 2

- [X] T022 [P] [US2] Write `rt-test…/internal/CommandFailureReactionTest.java`: one case per row of the runtime table
  in [contracts/command-failure-reaction.md](contracts/command-failure-reaction.md) (step sender compensates →
  `SENDER_REACTED`; compensation sender → `SENDER_REACTED`; missing, terminal, unknown sender, already compensating →
  `IGNORED`; non-saga → `ANNOUNCED`); a rolled-back reaction rolls the callback's write back
- [X] T023 [P] [US2] Add redelivery cases to `tr-test…/support/MessageStoreContract.java`: state after an applied
  redelivery (contract rule 3); wrong status and unknown id; each reaction for a saga-scoped command (rule 2); events
  and non-saga commands with a null reaction apply; a second `setAside` with `IGNORED` keeps `SENDER_REACTED`
- [X] T024 [P] [US2] Add to `tr-test…/support/TransportAcceptanceSuite.java`: a set-aside command, fixed and
  redelivered through `MessageStoreQueries.redeliver(id, request)`, is handled once within one second with a long poll
  interval (SC-002); a redelivery that fails again is set aside again with the operator action kept
- [X] T025 [P] [US2] Add `pg-test…/PostgresMessageOperationsContainerTest.java` (`@Tag("container")`): two connections
  redeliver one message at once → exactly one `Applied` (FR-006)
- [X] T026 [P] [US2] Write `st-test…/actuator/SagaMessagesEndpointWriteTest.java`: redeliver 200 with the message,
  404, 409 with `reason`/`status`/`sagaId`, 400 for a blank reason, 401 without a principal, refused under the default
  read-only access

### Implementation for User Story 2

- [X] T027 [US2] Runtime: implement the new `receiveFailure` overload in the runtime's `CommandReceiver` and pass the
  reaction from `rt…/internal/CommandFailureHandler.java` through `StartCompensation.java`,
  `RecordCompensationCommandFailure.java`, `ReportCommandFailure.java` and the `ignore` path (`HandleCommand.java`);
  the 012 overload delegates
- [X] T028 [US2] Transport: `tr…/internal/Relay.java` calls the new overload and passes the reaction to
  `MessageStore.setAside(..., reaction)`; the pre-022 fallback passes `UNKNOWN`
- [X] T029 [US2] Implement `setAside(..., reaction)` (never downgrading `SENDER_REACTED`) and `redeliver(messageId,
  OperatorAction, now)` in `tr-test…/support/InMemoryMessageStore.java` and `pg…/PostgresMessageStore.java` (one
  conditional `UPDATE … RETURNING`, then one read to name the rejection)
- [X] T030 [US2] Implement `MessageStoreQueries.redeliver(String, OperatorRequest)` in `tr…/MessageStoreQueries.java`:
  build the `OperatorAction` from the transport clock, map `UnsupportedOperationException` to `NOT_SUPPORTED`, signal
  the relay on `Applied`; deprecate `redeliver(String)` with a Javadoc pointer
- [X] T031 [US2] Add the write operation `POST /actuator/sagamessages/{messageId}/{action}` for `redeliver` to
  `st…/actuator/SagaMessagesEndpoint.java` (principal, reason, status mapping per the contract)
- [X] T032 [US2] Run the US2 tests, the runtime suite and `OutboxCommandFailure*` tests (Property 39 unchanged)

**Checkpoint**: W17's redelivery runbook is replaceable; saga-scoped commands whose sender reacted are refused.

---

## Phase 5: User Story 3 - Discard a message that must never run (Priority: P2)

**Goal**: discard one set-aside message: `CANCELLED` with the operator's record, never delivered, no second report,
not revived by a keyed append, set-aside count and `ATTENTION` cleared.

**Independent Test**: discard a set-aside command over Actuator; it shows as `CANCELLED` with reason and operator, is
never delivered even after a restart, and the set-aside count drops by one.

### Tests for User Story 3

- [X] T033 [P] [US3] Add discard cases to `tr-test…/support/MessageStoreContract.java`: state after discard (contract
  rule 4); never leased, also after `release`; wrong status/unknown id; `appendIfAbsent` with the discarded id skips
  it; `purgeConsumed` removes it after the cutoff
- [X] T034 [P] [US3] Add to `tr-test…/support/TransportAcceptanceSuite.java`: a discarded command is not delivered
  across a transport restart (SC-004); a discarded saga-scoped command changes no saga instance (no second report)
- [X] T035 [P] [US3] Add a keyed revival case to `pg-test…/PostgresMessageOperationsContainerTest.java`: a keyed send
  after a discard is skipped and logged `saga.command.duplicate`
- [X] T036 [P] [US3] Extend `st-test…/actuator/SagaMessagesEndpointWriteTest.java` with `discard` (200, 409 on a
  discarded message) and `st-test…/actuator/ActuatorTest.java` with "the only set-aside message discarded → health
  no longer `ATTENTION`"

### Implementation for User Story 3

- [X] T037 [US3] Implement `discard(messageId, OperatorAction, now)` in `tr-test…/support/InMemoryMessageStore.java`
  and `pg…/PostgresMessageStore.java`; add `AND saga_message_store.operator_action IS DISTINCT FROM 'DISCARDED'` to
  `REVIVE_CANCELLED` and the same rule to the in-memory store's revival
- [X] T038 [US3] Implement `MessageStoreQueries.discard(String, OperatorRequest)` in `tr…/MessageStoreQueries.java`
- [X] T039 [US3] Add the `discard` action to `st…/actuator/SagaMessagesEndpoint.java`
- [X] T040 [US3] Run the US3 tests and the 021 keyed-command suites (Property 51 unchanged apart from discarded ids)

**Checkpoint**: a message that must never run has a supported way out.

---

## Phase 6: User Story 4 - Writes are protected and audited like saga repairs (Priority: P1)

**Goal**: writes off by default, principal and reason required, every applied write logged and counted.

**Independent Test**: with default settings a write is refused; with `access=unrestricted` and no principal it answers
401; with a principal it applies and one structured log line names action, message, operator and reason.

### Tests for User Story 4

- [X] T041 [P] [US4] Write `tr-test…/internal/MessageOperationsTelemetryTest.java`: counter
  `saga_forge.message.operations` with `action` and `result` attributes for every result; INFO log line per applied
  write with the fields of [contracts/message-operations-api.md](contracts/message-operations-api.md); DEBUG line for
  a refused one
- [X] T042 [P] [US4] Add `ex-spring-test…/SagaMessagesEndpointWebContainerTest.java` (`@Tag("container")`, as
  `SagasEndpointWebContainerTest`): over HTTP with Spring Security, read role lists, write role redelivers and
  discards, anonymous write 401, default access refuses writes

### Implementation for User Story 4

- [X] T043 [US4] Add the counter and the log events to `tr…/internal/TransportInstrumentation.java` and call them from
  `tr…/MessageStoreQueries.java`
- [X] T044 [US4] Configure the Spring example's test security and `management.endpoint.sagamessages.access` in
  `saga-forge-example-spring/src/test/resources/` for T042, and make `SendReceiptCommand` failable on demand there
- [X] T045 [US4] Run the US4 tests and `mvn -Pcontainer-tests -pl saga-forge-example-spring -am verify`

**Checkpoint**: a security review can grant read and write separately; every action is traceable (SC-003, SC-005).

---

## Phase 7: User Story 5 - Test an application's handling of an operator action (Priority: P3)

**Goal**: fixture and Spring test mode let a test redeliver or discard a given-up command and expect the result.

**Independent Test**: in a fixture test, a failing outbox command is set aside, discarded through the fixture's
operator call, and `expectCommandDiscarded` passes; a redelivered one with a now-succeeding handler is handled once.

### Tests for User Story 5

- [X] T046 [P] [US5] Write `fx-test…/MessageOperationsFixtureTest.java`: `messages().list` shows the given-up command;
  `whenMessageOperator(ops -> ops.discard(...))` then `expectCommandDiscarded` passes and `expectCommandSetAside` for
  it fails; redelivery with a now-succeeding handler runs it once; `reset()` clears the register
- [X] T047 [P] [US5] Add a case to `fx-test…/OutboxCommandFailureParityTest.java`: fixture and in-memory relay give the
  same `MessageOperationResult` for a redelivery after each reaction
- [X] T048 [P] [US5] Add `sbt-test…/MessageOperationsTestModeTest.java`: in Spring test mode the attached fixture's
  `messages()` sees a command set aside by application code and discards it

### Implementation for User Story 5

- [X] T049 [US5] Implement `fx…/SetAsideCommands.java` (register, rollback participant, cleared by `reset()`) and keep
  each given-up command with its reaction from `fx…/LoopBackTransport.java` (new `receiveFailure` overload)
- [X] T050 [US5] Implement `fx…/FixtureMessageOperations.java` (same rules as the store; redelivery hands the command
  back to `LoopBackTransport` with a fresh attempt count) and add `messageId()` to `fx…/CommandSetAside.java`
- [X] T051 [US5] Add `SagaFixture.messages()` and `whenMessageOperator(Consumer<MessageOperations>)` to
  `fx…/SagaFixture.java`, `expectCommandDiscarded(Class<?>)` to `fx…/Then.java`, and wire both through
  `fx…/InMemorySagaInfrastructure.java`; document them in `saga-forge-test/README.md`
- [X] T052 [US5] Run `mvn -pl saga-forge-test,saga-forge-spring-boot-test -am verify`

**Checkpoint**: applications can test the operator path without a database.

---

## Phase 8: Polish & Cross-Cutting Concerns

- [X] T053 [P] Add Property 54 to `.kiro/specs/saga-forge-framework/design.md` (text in
  [contracts/command-failure-reaction.md](contracts/command-failure-reaction.md)) and extend its closing paragraph with
  the 023 sentence
- [X] T054 [P] Guide: a "Set-aside messages" section in `docs/guide/operations.md` (listing, redeliver, discard, the
  saga-scoped rule, access model, `curl` examples from the Spring example test); remove hand-SQL advice; mention
  discard in the outbox recipe of `docs/guide/recipes.md`; `docs/guide/testing.md` for the fixture calls;
  `docs/guide/limitations.md` for G-023-01 to G-023-07; snippets copied from compiling code with their source file
- [X] T055 [P] Starter README (`saga-forge-spring-boot-starter/README.md`): the `sagamessages` endpoint, its access
  properties and answers; `docs/architecture.md` operations paragraph
- [X] T056 [P] Update `docs/agents/saga-forge/SKILL.md` and `docs/agents/AGENTS-snippet.md`, then run
  `docs/guide/build-llms-full.sh`
- [X] T057 [P] `.specify/memory/memory.md`: close G-ADOPT-16; add G-023-01 to G-023-07 from
  [research.md](research.md#gaps-to-record-in-memorymd-during-implementation); `.specify/memory/roadmap.md`: mark 023
  done
- [X] T058 [P] `CHANGELOG.md` "Added" entry; `AGENTS.md` "Current Status" bullet for 023 and the module map lines for
  `core.operations` and the starter endpoint
- [X] T059 Run `mvn spotless:apply`, then the whole build `mvn -Pcontainer-tests verify` and the release build
  `mvn -P release -Dgpg.skip -DskipTests install`; record the test count in `AGENTS.md` (SC-006)
- [X] T060 Walk through [quickstart.md](quickstart.md) section 4 against the Spring example and tick the spec's
  acceptance scenarios

---

## Dependencies & Execution Order

### Phase dependencies

- Setup (Phase 1) → Foundational (Phase 2) → stories.
- US1 (Phase 3) after Foundational. US2 needs US1's `MessageStoreQueries` and endpoint skeleton (T018, T020). US3
  needs US2's endpoint write operation (T031) and the store's write pattern (T029). US4 needs US2 and US3 writes. US5
  needs the reaction plumbing (T027) and the core API; it is independent of the endpoint.
- Polish after the stories it documents; T059 last but one, T060 last.

### Within each story

- Tests first and failing, then store → transport → starter.
- `MessageStoreContract` cases run against both stores; the Postgres run needs `-Pcontainer-tests`.

### Parallel opportunities

- Phase 2: T003–T009 in parallel (separate core files); T010–T013 in sequence.
- US1: T014, T015, T016 together.
- US2: T022–T026 together; T027 (runtime) and T029 (stores) in parallel after the tests.
- US3: T033–T036 together.
- US5 can run beside US3/US4 once T027 is done.
- Polish: T053–T058 together.

### Parallel example: User Story 2

```text
T022 rt-test…/internal/CommandFailureReactionTest.java
T023 tr-test…/support/MessageStoreContract.java (redelivery cases)
T025 pg-test…/PostgresMessageOperationsContainerTest.java
T026 st-test…/actuator/SagaMessagesEndpointWriteTest.java
```

## Implementation Strategy

### MVP first

Phases 1–3 (US1): operators see set-aside messages without SQL. Then US2 replaces the adopter's redelivery runbook
(W17); stop and validate with the US2 independent test before going on.

### Incremental delivery

US1 → US2 → US3 → US4 → US5, each green on its own with `mvn verify` (container suites at each checkpoint touching
Postgres or the Spring example). Polish and the whole build close the feature.

## Implementation notes (2026-12-06)

Where tests landed differently from the task text:

- Core record and default tests are consolidated in `MessageOperationsRecordsTest` and `OperatorDefaultsTest`.
- The Postgres concurrency and unreadable-payload cases are in `PostgresMessageStoreContainerTest`
  (`concurrentRedelivery`, `findUnreadable`), not a separate `PostgresMessageOperationsContainerTest`.
- The endpoint's read and write cases are one `SagaMessagesEndpointTest` (starter), not separate read/write classes.
- Telemetry (T041) is covered in the transport's `MessageOperationsTest`, not a separate telemetry test class.
- T049: `SetAsideCommands` is not a rollback participant: a give-up happens after the delivering unit of work ended, so
  nothing rolls it back (memory.md G-023-08). It is cleared by `reset()`.
- T044: `SendReceiptCommand` was already failable (`CustomerNotifications.failNextReceipts`); the test uses
  `AddressRejectedException`, final by `saga-forge.failures.final-types`.
- Added beyond the tasks: Spring test mode registers the fixture's `messages()` as the `MessageOperations` bean, so the
  `sagamessages` endpoint answers in context tests.
- T060: the quickstart §4 steps 1 to 4 are walked by `SagaMessagesEndpointWebContainerTest` (list, redeliver as alice,
  discard, refusals). Step 5 (a saga's command refused `SENDER_REACTED`) cannot be walked in the Spring example, whose
  saga sends no outbox command (G-019-08); it is covered by `TransportAcceptanceSuite.reactedCommandRefused`,
  `MessageOperationsFixtureTest.reactedSagaCommandRefused` and `OutboxCommandFailureParityTest`.
