# Feature Specification: Sender-Supplied Command Identity

**Feature Branch**: `021-sender-command-identity`

**Created**: 2026-12-03

**Status**: Draft

**Input**: User description: "021 sender-supplied command identity (roadmap feature 021, `.specify/memory/roadmap.md`
"### 021: Sender-supplied command identity"; closes G-ADOPT-06 and G-ADOPT-09; booking-service feedback SF-9, SF-15,
W14, W16). Inside a saga, command identity is solid; outside a saga, `send` takes a random `CommandId.unscoped` and
`schedule` a message id built from the random unit-of-work id, so an at-least-once listener (a Spring Modulith policy)
appends a second message on every redelivery. Scope: `CommandId.derived(commandType, key...)`; `send(command, key)` and
`schedule(command, at, key)` whose stored message id and handler `CommandId` come from the key; schedule-if-absent,
`reschedule(key, at)` and `cancel(key)`; the message store refuses a second message with the same identity; the
in-memory store, the fixture and the Spring test mode follow; inside a saga step the saga-scoped identity stays the
default. Out of scope: deduplicating events; business deduplication of user intent. Open questions: how long a consumed
key is refused, whether a send with a consumed key is dropped or reported, whether the key is scoped by command type,
whether rescheduling a delivered message is an error, and how an immediate (`IN_UNIT_OF_WORK`) send with a key
behaves." (full text in the `/speckit-specify` request of 2026-12-03)

## Context

Inside a saga, a command's identity is a pure function of where it was sent from: the instance, the step, the command
type and its position (`CommandId.of`, 005). A relayed outbox command is marked consumed in its handler's transaction,
so a redelivery never runs a handler twice, and a handler that passes `commandId.value()` on to an outside system is
safe against its own retries.

Outside a saga none of that holds. `CommandGateway.send` gives the command a random `CommandId.unscoped`, and
`schedule` gives the stored message an id built from the random unit-of-work id. Application code that sends from an
at-least-once listener (a Spring Modulith `@ApplicationModuleListener` policy is redelivered after any failure) appends
a second command on each redelivery, and the message store cannot tell it from the first. Saga Forge never sees the
listener's publication id, so it cannot derive an identity itself: the sender has to supply one.

The first adopter works around it (G-ADOPT-06, G-ADOPT-09; booking-service W14, W16):

- every command carries a business key, and handlers keep two idempotency paths: `commandId.value()` when a saga sent
  the command, the business key when a policy did;
- every scheduled command carries its due time, so that a stale one is ignored. That still lets two commands for the
  same due time both run (two reminder emails), so handlers whose effect must happen once also check "already done for
  this due date" on the aggregate.

This feature lets the sender name the command. The same key from any sender gives the same `CommandId`, so a handler has
one idempotency path. The message store holds at most one message per identity, so a redelivered sender stores nothing
new, and a keyed scheduled command can be found again to move or withdraw it.

### What the code already provides

Checked against master on 2026-12-03:

- `saga_message_store.message_id` is `UNIQUE` in Postgres, and an outbox command's message id is already its
  `CommandId.value()` (`LogAppender`). Today a second append with the same id fails with a constraint violation and
  rolls the sender's unit of work back. This feature turns that into "already stored: nothing to do". No new column or
  migration is expected; the plan confirms it against `PostgresMessageStore` and the Modulith interop store.
- A scheduled command's message id is `unitOfWorkId + ":scheduled:" + n`, not its `CommandId` (`UnitOfWork`), and a
  scheduled command keeps a step-scoped `CommandId` when a saga step schedules it.
- Consumed messages are kept for `saga-forge.transport.retention` (7 days by default) and then removed by the retention
  sweep. Set-aside messages are not removed by it.

## Decisions Taken In This Spec

These settle the open questions in the request; each is reflected in the requirements below.

- **D1: The key is scoped by command type.** A keyed identity is a name-based value over the command's type and the
  key's parts. The same key used for two command types gives two identities, so senders don't have to prefix keys with
  a purpose. The same key for the same type from two different senders gives one identity, by intent: they mean the
  same command.
- **D2: A key is refused while its message is retained.** A keyed command whose identity matches a stored message, in
  any status but cancelled (pending, being delivered, consumed or set aside), is not stored again. A cancelled message
  was never handled, so a keyed command with its identity replaces it and is stored as a new one (revised 2026-12-06,
  booking-service SF-26, memory.md G-ADOPT-19: a withdrawn deadline set again for the same key was lost silently). Once the retention
  sweep has removed the message, the key is free. The guarantee is therefore "at most once while the message is
  retained", and applications that may resend a key after the retention window must choose a longer window or check
  the business state themselves. There is no separate key table and no second retention setting.
- **D3: A duplicate keyed send is dropped, not reported as an error.** The sender's unit of work commits normally. The
  drop is visible as a diagnostic log entry naming the command type and identity, a telemetry counter, and, for
  `schedule`, the returned handle, which is the existing message's. The first stored payload wins: a duplicate with a
  different payload is dropped too, and the diagnostic says the payloads differ when the store can tell.
- **D4: Reschedule and cancel by key only act on a pending message.** `reschedule(key, at)` moves the due time of a
  keyed scheduled command that has not been handed over yet and answers whether it did. A message that is being
  delivered, consumed, set aside, cancelled or unknown is left alone and the answer is `false`, as `cancel` does since
  017. Neither throws for those states.
- **D5: An immediate send with a key gets the identity, not deduplication.** An `IN_UNIT_OF_WORK` command stores no
  message, so the store cannot refuse a second one. A keyed immediate send runs its handler with the key-derived
  `CommandId`, and the handler deduplicates through it, exactly as it does today with a saga-scoped identity. Within one
  unit of work, a second keyed send with the same identity is skipped, as repeated saga-scoped identities already are.
- **D6: Saga-scoped identity stays the default.** A saga step's unkeyed `send` and `schedule` keep their identities and
  behaviour. Keyed sends from inside a saga step: D8.
- **D7: The key is a call argument.** It is passed with each `send` or `schedule`, not declared on the command type
  (Principle II): one command type can be sent by several senders, each with its own key.
- **D8: A keyed call inside a saga step keeps the saga scope** (user decision, 2026-12-03). The identity still names the
  instance and the step, so 012's failure feedback and compensation work unchanged, but its value comes from the type
  and key. An application port shared by saga steps and policies then behaves the same from both. Rejected: refusing
  keyed calls in saga steps (shared ports would have to branch) and treating them as non-saga sends (a final failure
  would silently stop reaching the saga). Because the value no longer depends on the step, a step that sends the same
  key twice, or two instances that send the same key, share one message: the first sender's saga is the one told of a
  failure. The plan must check that 012's failure routing, the step's handled-command record and 015's views accept a
  saga-scoped identity whose value is key-derived.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - A redelivered policy sends its command once (Priority: P1)

An application module reacts to a domain event in an at-least-once listener and sends an outbox command to another
module. The listener fails after sending and is redelivered, twice. The developer passes a key built from the business
identity of what the command means ("open the inquiry for request 42").

**Why this priority**: duplicate side effects are the defect this feature exists to remove; every other story builds on
the store refusing a second message with the same identity.

**Independent Test**: run a listener that sends a keyed outbox command and then throws, redeliver it three times, and
check that one message was stored and the handler ran once.

**Acceptance Scenarios**:

1. **Given** a policy that sends `OpenInquiry` with key `request-42` from an outbox-delivered command type, **When** the
   policy runs three times, **Then** the message store holds one `OpenInquiry` message, its handler runs once, and the
   second and third sends commit without error and leave one diagnostic each.
2. **Given** the same policy, **When** two copies of it run concurrently in two transactions, **Then** exactly one
   message is stored and neither sender fails.
3. **Given** a keyed send whose message was consumed and is still retained, **When** the same key is sent again,
   **Then** nothing is stored and the handler does not run again.
4. **Given** a keyed send whose consumed message was removed by the retention sweep, **When** the same key is sent
   again, **Then** a new message is stored and handled.

---

### User Story 2 - A handler has one idempotency path (Priority: P1)

A command handler calls an outside system (a payment provider) and passes `commandId.value()` as the provider's
idempotency key. The same command type is sent by a saga step in one flow and by a policy in another.

**Why this priority**: it removes the second idempotency path adopters keep today, which is where mistakes hide.

**Independent Test**: send a command with a key from outside a saga, redeliver it, and check that the handler saw the
same `CommandId` value on each run and that the value equals the derived identity computed from the type and key.

**Acceptance Scenarios**:

1. **Given** a keyed outbox command whose handler fails once and is retried by the relay, **When** the retry runs,
   **Then** the handler sees the same `CommandId` value as on the first attempt.
2. **Given** the derived identity of a command type and key, computed by application code, **When** a keyed command of
   that type and key is handled, **Then** the handler's `CommandId` value equals it, in every process and after a
   restart.
3. **Given** a keyed immediate (`IN_UNIT_OF_WORK`) command, **When** it is sent, **Then** its handler runs at once with
   the key-derived `CommandId`.

---

### User Story 3 - Schedule once, move it, withdraw it (Priority: P1)

A policy schedules a reminder for a booking's balance due date, keyed by booking and due date. The policy may be
redelivered; later the due date changes, or the booking is cancelled.

**Why this priority**: it removes the stale-due-time convention and the "already done for this date" checks that
adopters write on every aggregate whose scheduled effect must happen once.

**Independent Test**: schedule a keyed command three times, reschedule it, and check with the test clock that it runs
once at the new time; schedule another and cancel it by key, and check that it never runs.

**Acceptance Scenarios**:

1. **Given** a policy that schedules `SendBalanceReminder` with key `booking-7/2027-01-10` for 2027-01-03, **When** the
   policy runs three times, **Then** one scheduled message exists, each call returns the same handle, and the command
   runs once when due.
2. **Given** that pending scheduled command, **When** the application reschedules the key to 2027-01-05, **Then** the
   command does not run on 2027-01-03 and runs once on 2027-01-05.
3. **Given** a pending keyed scheduled command, **When** the application cancels it by key, **Then** it never runs, and
   a later `schedule` with the same key stores it again and it runs once (D2 as revised for SF-26).
4. **Given** a keyed scheduled command that already ran, **When** the application reschedules or cancels its key,
   **Then** the call answers `false` and nothing changes.

---

### User Story 4 - The same behaviour in tests (Priority: P2)

A developer tests a policy with the saga test fixture, and the wiring with the Spring context test mode (020), with no
database.

**Why this priority**: adopters test policies without containers; the guarantee has to hold where they test it.

**Independent Test**: in a fixture test and in a Spring context test, redeliver a policy that sends and schedules keyed
commands, and check one recorded command and one scheduled command each.

**Acceptance Scenarios**:

1. **Given** the saga test fixture, **When** a keyed command is sent three times, **Then** one command is recorded and,
   with real handlers, handled once.
2. **Given** the Spring context test mode, **When** a listener that sends a keyed command is redelivered, **Then** one
   command is stored and handled.
3. **Given** a fixture that is reset between tests, **When** the same keyed command is sent before and after the reset,
   **Then** its `CommandId` value is the same both times (unlike counter-based identities, G-020-09).

---

### Edge Cases

- A blank key, a key with no parts or a blank part is rejected at the call with an error naming the command type; the
  sender's unit of work is marked for rollback, as for any invalid `send`.
- Key parts are combined unambiguously: `("a/b", "c")` and `("a", "b/c")` give different identities.
- A keyed command sent twice within one unit of work: the second is skipped (D5) and stores nothing.
- A keyed `schedule` whose key was sent with `send` earlier (or the reverse) for the same type: one identity, so the
  second is dropped (D1, D3).
- A keyed command whose first message is set aside: the key stays used until an operator redelivers or the message is
  removed; a resend stores nothing (D2).
- `reschedule` to a time in the past makes the command due at once.
- `reschedule` or `cancel` of a key scheduled earlier in the same unit of work acts on the batch before it is stored.
- The sender's unit of work rolls back after a keyed send: nothing is stored, and the key stays free.
- An outbox that cannot store commands, or cannot schedule, fails a keyed outbox send or keyed `schedule` as it fails
  the unkeyed ones today.
- A saga step sends a keyed outbox command whose key a policy already used: one message; if it fails for good, the
  saga that sent first (if any) is told (D8). A policy-first message carries no saga, so no saga is told.
- A Modulith-interop store (outbox commands kept in Spring Modulith's registry) must honour the same rule, or startup
  refuses keyed sends with a message naming the property to change; the plan decides which.

## Requirements *(mandatory)*

### Functional Requirements

**Identity**

- **FR-001**: Core MUST offer a key-derived command identity, computed from the command's type and one or more non-blank
  key parts, deterministic across calls, processes and restarts, and short enough to pass to an outside system as an
  idempotency key, like a saga-scoped identity's value.
- **FR-002**: Two keyed identities MUST be equal exactly when command type and key parts are equal (D1), and the parts
  MUST be combined so that no two different part lists give the same identity.
- **FR-003**: An identity MUST record whether its value was derived from a key, independently of whether it is
  saga-scoped (D8), so that diagnostics, failure reports and telemetry can say how it was formed; a random unscoped
  identity stays distinguishable from both.

**Sending and scheduling with a key**

- **FR-004**: `CommandGateway` MUST offer a keyed send: the command is handled, or stored for handling, with the
  key-derived identity as its `CommandId`, and for an outbox command as its stored message id.
- **FR-005**: `CommandGateway` MUST offer a keyed schedule: the scheduled message's id and the handler's `CommandId` come
  from the key, and the returned handle is the same for every call with that type and key.
- **FR-006**: A keyed outbox send or keyed schedule whose identity matches a message the store still holds, in any
  status but cancelled, MUST store nothing new and MUST NOT fail the sender (D2, D3); one matching a cancelled
  message MUST replace it. For `schedule` it returns the existing handle.
- **FR-007**: Two concurrent senders with the same type and key MUST end with exactly one stored message and neither
  failing.
- **FR-008**: A dropped duplicate MUST be logged as a diagnostic (with the command type, the identity and whether the
  payload differed, when known) and counted in telemetry; it MUST NOT include the payload.
- **FR-009**: A keyed immediate (`IN_UNIT_OF_WORK`) send MUST run its handler with the key-derived `CommandId`; within one
  unit of work, a repeated identity MUST be skipped (D5).
- **FR-010**: `CommandGateway` MUST offer reschedule by type and key, moving a pending keyed scheduled command's due time
  and answering whether it did; for a message that is not pending, or unknown, it MUST change nothing and answer `false`
  (D4).
- **FR-011**: `CommandGateway` MUST offer cancel by type and key, equivalent to cancelling the handle that the keyed
  schedule returned.
- **FR-012**: A keyed send or schedule from inside a saga step MUST keep the saga scope: its `CommandId` names the saga
  instance and the step, so a final failure is reported to the sending saga as in 012, while its value is derived from
  the type and key instead of the step position (D8). The same key from a saga step and from a policy therefore gives
  the same value, and the store holds one message for it.
- **FR-013**: Unkeyed `send` and `schedule` MUST keep their current identities and behaviour, inside and outside sagas.

**Storage**

- **FR-014**: The `MessageStore` contract MUST state that an append whose message id is already stored stores nothing and
  reports it to the caller, atomically with respect to concurrent appends; `MessageStoreContract` MUST cover it for every
  shipped store.
- **FR-015**: `PostgresMessageStore`, the test-scope in-memory store, the fixture's store and the Spring test mode's store
  MUST honour FR-014. The Modulith interop store MUST honour it or startup MUST refuse keyed sends there (Edge Cases).
- **FR-016**: The message store MUST find a pending scheduled message by its id and move its due time in the caller's
  transaction (for FR-010).
- **FR-017**: Any schema change MUST follow the migration rules (a new `V<N>`, `schema.sql`, an upgrade script, a
  `schema-levels` snapshot); none is expected (Context).

**Tests, fixture and documentation**

- **FR-018**: The saga test fixture MUST support keyed sends and schedules with the same drop, reschedule and cancel
  behaviour, and keyed identities MUST be unaffected by `SagaFixture.reset()`.
- **FR-019**: The Spring context test mode (020) MUST give the same behaviour through its in-memory store.
- **FR-020**: The guide MUST gain a recipe "Sending a command from a policy" (keyed send and schedule, choosing a key,
  the retention window) and update the limitations; `docs/agents` and `llms-full.txt` follow.
- **FR-021**: `.kiro/specs/saga-forge-framework/design.md` MUST gain Property 51: "a command sent or scheduled twice with
  the same type and key is stored at most once while its message is retained, and its handler always sees the same
  `CommandId`".

### Key Entities

- **Command key**: one or more non-blank text parts the sender chooses to name what the command means (for example a
  booking id and a due date). Combined with the command type it determines the command's identity.
- **Keyed command identity**: the `CommandId` derived from command type and key; it is the stored message id of a keyed
  outbox or scheduled command and the identity its handler sees.
- **Stored message**: as today; its id is now, for keyed commands, a value the sender can reproduce, which is what makes
  "already stored" and "find it again" possible.
- **Scheduled command handle**: as today (`ScheduledCommandId`); for a keyed schedule it is the same for every call with
  the same type and key.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: A sender that runs the same keyed send 3 times (sequentially or concurrently) causes exactly 1 handler run,
  on Postgres and in both in-memory test setups.
- **SC-002**: A keyed scheduled command scheduled 3 times and rescheduled once runs exactly once, at the new time.
- **SC-003**: Across retries and redeliveries of a keyed command, its handler sees 1 distinct identity value.
- **SC-004**: An adopter can remove its second idempotency path and its "already done for this due date" checks: the
  example and the guide recipe show a policy with no business-key deduplication code that still runs its effect once.
- **SC-005**: No existing test changes its expected identities: unkeyed sends behave exactly as in 0.6.1.

## Assumptions

- The retention window (default 7 days) is long enough for the redelivery windows adopters see; the guide says how to
  lengthen it.
- Keys carry no secrets: they end up in the message store, logs and telemetry as part of the identity, like the business
  keys adopters use today.
- Events are not deduplicated by this feature, and business deduplication of user intent (request fingerprints) stays
  in applications.
- The Kafka transport is not built; when it is, it carries the keyed identity as the message key or header (recorded as a
  gap when this feature closes).
- 022 (failure reports for non-saga outbox commands) will carry the key-derived identity so senders can correlate a
  failure with what they sent; this feature only provides the identity.
