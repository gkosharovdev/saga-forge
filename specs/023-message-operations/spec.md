# Feature Specification: Message Operations

**Feature Branch**: `023-message-operations`

**Created**: 2026-12-06

**Status**: Draft

**Input**: User description: "roadmap item 023" — Message operations: list, redeliver and discard set-aside messages,
audited (roadmap `.specify/memory/roadmap.md` "### 023: Message operations"; closes G-ADOPT-16; booking-service SF-23,
issue #36; replaces the adopter's SQL redelivery runbook W17).

## Context

The in-memory transport (007) sets a message aside when its consumer fails `max-attempts` times, fails with a final
failure (012, 022) or cannot be read. A set-aside message is never delivered again unless an operator asks, and it is
never removed. Today (checked on master, 2026-12-06):

- Only Java code can see or move such a message: `MessageStoreQueries.find(MessageQuery)` and
  `MessageStoreQueries.redeliver(messageId)`. Nothing records who asked for a redelivery.
- The starter's `sagaforge` Actuator endpoint has one read operation: counts per status, leadership, schema.
- There is no supported way to withdraw a set-aside message that must never run. `CANCELLED` exists (017) but only
  for waiting scheduled messages.
- Operators run SQL against `saga_message_store`. It depends on internal columns, skips the relay's wake-up signal (so
  the message waits for the next poll) and leaves no record of the operator.

015 built the operator surface for saga instances (`SagaOperations`, `OperatorRequest`, `RepairResult`, the `sagas`
endpoint with Boot's access model and an authenticated principal). This feature gives set-aside messages the same
treatment.

Since 012, a saga-scoped outbox command (its identity names a saga instance) that is given up on is reported to its
sending saga in the same transaction that sets it aside, and that saga reacts (usually by compensating). Since 022, a
non-saga outbox command given up on publishes one `CommandFailed` event. Both facts shape what redelivering or
discarding such a message may do.

## Clarifications

### Session 2026-12-06

- Q: When the sending saga already reacted to a saga-scoped command's failure, may an operator redeliver the command?
  → A: Refuse only if that saga reacted to this command's failure (compensation started by it, or `COMPENSATION_FAILED`
  because of it); allow it when the report changed nothing, such as a `COMPLETED` saga (FR-008).

## User Scenarios & Testing *(mandatory)*

### User Story 1 - See which messages wait for an operator (Priority: P1)

An operator is alerted by the set-aside gauge or the `ATTENTION` health status. They list the set-aside messages over
Actuator, filter them (by payload type, source saga, ordering key), page through them, and for each see its id, kind
(event, command, deadline), payload type, ordering key, why it was set aside, how many attempts it had, its last
failure, when it was set aside, the saga instance it belongs to (when saga-scoped), and any earlier operator action on
it. They can ask for one message with its payload.

**Why this priority**: Nothing else can be done safely without seeing the messages; it also replaces the read half of
the SQL runbook with no write access granted.

**Independent Test**: Set a command aside by making its handler throw until `max-attempts`; read the listing over
Actuator with read access only; the message appears with its reason, attempts, last failure and saga id.

**Acceptance Scenarios**:

1. **Given** two messages set aside (one `MAX_ATTEMPTS`, one `FINAL_FAILURE`) and ten consumed ones, **When** the
   operator lists messages without a status filter, **Then** exactly the two set-aside messages are returned, in the
   order they were appended, without payloads.
2. **Given** more set-aside messages than one page holds, **When** the operator follows the returned cursor, **Then**
   each message is returned exactly once across the pages, even if a message on an earlier page is redelivered between
   the calls.
3. **Given** a set-aside message, **When** the operator asks for it by id, **Then** the answer includes its payload
   as stored, and an unknown id answers "not found".
4. **Given** a message redelivered or discarded earlier, **When** the operator lists messages with that status,
   **Then** the message shows the operator, the reason, the action and its time.

---

### User Story 2 - Redeliver a message after the cause is fixed (Priority: P1)

The operator fixed the cause (deployed a handler fix, restored a downstream service) and redelivers the message with a
reason. The message becomes due at once with a fresh attempt count, the relay is woken, the message runs once, and the
operator's name, reason and time stay with the message and appear in the log.

**Why this priority**: This is the adopter's actual runbook (W17) and the acceptance criterion of the roadmap item.

**Independent Test**: Set a non-saga outbox command aside, fix the handler, redeliver it over Actuator with write
access and a principal; the handler runs exactly once and the listing shows the operator.

**Acceptance Scenarios**:

1. **Given** a set-aside command whose handler now succeeds, **When** an authenticated operator redelivers it with a
   reason, **Then** the answer is "applied", the command is handled once without waiting for the relay's next poll, its
   status ends `CONSUMED`, and the operator, reason and time are recorded with it.
2. **Given** a redelivered message whose handler still fails, **When** the relay exhausts its attempts again, **Then**
   it is set aside again with a fresh attempt count used up, and the earlier operator action stays visible.
3. **Given** a message that is not set aside (unconsumed, consumed, cancelled), **When** the operator redelivers it,
   **Then** the answer is "not applied: wrong status", naming the current status, and nothing changes.
4. **Given** two operators redelivering the same message at the same time, **When** both requests run, **Then**
   exactly one answers "applied" and the message is delivered once.
5. **Given** a saga-scoped command whose failure started its saga's compensation, **When** the operator redelivers
   it, **Then** the answer is "not applied: sender reacted", naming the saga instance, and the command does not run.
6. **Given** a saga-scoped command sent by an end step whose saga was already `COMPLETED` when the failure was
   reported, **When** the operator redelivers it, **Then** the answer is "applied" and the command runs once.

---

### User Story 3 - Discard a message that must never run (Priority: P2)

The operator decides a set-aside message must never run (the order was cancelled by hand, the payload refers to data
that no longer exists, the payload type was removed). They discard it with a reason. The message ends `CANCELLED`,
is never delivered, no longer counts as set aside (so the gauge and the `ATTENTION` status clear) and keeps the
operator's record.

**Why this priority**: Without it, a message that must not run keeps the set-aside alert on forever, and operators
are tempted to `UPDATE` the status by hand, which the adopter was told not to do.

**Independent Test**: Discard a set-aside command over Actuator; it shows as `CANCELLED` with the reason and operator,
is never delivered even after a restart, and the set-aside count drops by one.

**Acceptance Scenarios**:

1. **Given** a set-aside message, **When** an authenticated operator discards it with a reason, **Then** the answer
   is "applied", the message is `CANCELLED` with the operator, reason and time, and it is never delivered.
2. **Given** a discarded message, **When** the operator redelivers or discards it again, **Then** the answer is "not
   applied: wrong status".
3. **Given** a saga-scoped command set aside, **When** it is discarded, **Then** the sending saga is not told again:
   it was told when the message was set aside (012), so the discard changes no saga instance.
4. **Given** the only set-aside message is discarded, **When** health is read, **Then** the starter's health
   indicator no longer reports `ATTENTION` for it.

---

### User Story 4 - Writes are protected and audited like saga repairs (Priority: P1)

The application's security team grants read access to the message listing to a monitoring role and write access to
an operator role, using the same Boot settings they already use for the `sagas` endpoint. Writes are off by default.

**Why this priority**: Redelivering or discarding a message is a production change; shipping it without the access
model would make the endpoint unusable for an adopter with a security review.

**Independent Test**: With default settings, a write answers that the operation is not available; with
`access=unrestricted` and no principal it answers 401; with a principal it applies.

**Acceptance Scenarios**:

1. **Given** default settings, **When** a redeliver or discard is requested over Actuator, **Then** it is refused
   (Boot's read-only access), and reads work.
2. **Given** write access granted and no authenticated principal, **When** a write is requested, **Then** it answers
   401 and nothing changes.
3. **Given** write access granted and a principal, **When** a write omits the reason, **Then** it answers 400 and
   nothing changes.
4. **Given** an applied write, **When** the logs are read, **Then** one structured line names the action, message id,
   payload type, operator and reason.

---

### User Story 5 - Test an application's handling of an operator action (Priority: P3)

A developer writes a fixture test (009) or a Spring context test (020) in which a command is set aside, then an
operator redelivers or discards it, and asserts the result.

**Why this priority**: Applications that react to `CommandFailed` or to a saga's compensation want to test the
operator path, but it is not needed for operators to use the feature.

**Independent Test**: In a fixture test, a failing outbox command is set aside, discarded through the fixture's
operator call, and `expectCommandDiscarded` passes; a redelivered one with a now-succeeding handler is handled once.

**Acceptance Scenarios**:

1. **Given** a fixture with a set-aside command, **When** the test discards it as an operator, **Then** an
   expectation for a discarded command passes and `expectCommandSetAside` for it fails.
2. **Given** a fixture with a set-aside command and the handler made to succeed, **When** the test redelivers it,
   **Then** the handler runs once and the recorded command shows the redelivery.

---

### Edge Cases

- **A message set aside as unreadable.** It can be listed (the payload as stored, not decoded) and discarded; a
  redelivery is allowed and is set aside again at once if the payload still cannot be read.
- **A non-saga command whose `CommandFailed` event was published (022).** Redelivery is allowed: the operator decides.
  If it fails for good again, a second `CommandFailed` with the same event id `<commandId>:FAILED` is published;
  consumers already deduplicate by event id. A discard publishes nothing.
- **A deadline message set aside.** Redelivery delivers it; the runtime ignores it as today (017) if the instance no
  longer waits for that deadline.
- **An event set aside** (its delivery to sagas failed outside a step, or it could not be read). Redelivery delivers it
  again; a saga whose step for it already completed reports `DUPLICATE` as today.
- **A redelivered message whose ordering key has earlier waiting messages.** It runs in its stored position, like any
  other unconsumed message (007 per-key order).
- **Several application instances (013).** A write on a standby instance applies to the shared store; the leader's
  relay picks the message up at its next poll (G-013-01), and the operator's answer says the message is due, not that
  it ran.
- **Spring Modulith interop.** The registry is Modulith's: the listing and writes answer that message operations are
  not available in that mode, naming Modulith's own tools.
- **A message removed by retention between listing and write.** The write answers "not found".
- **The operator name is longer than the accepted length, or the reason is blank or too long.** The write is refused
  with 400, as `OperatorRequest` refuses it for saga repairs.
- **A store written before this feature** (an application's own `MessageStore`). Listing works through the existing
  query; writes answer that the store does not support operator actions.

## Requirements *(mandatory)*

### Functional Requirements

**Listing**

- **FR-001**: Operators MUST be able to list messages filtered by status (default: set aside only), payload type,
  source saga (type and id), ordering key and kind, in the store's append order, a page at a time with a continuation
  cursor; the page size MUST be bounded.
- **FR-002**: Each listed message MUST show: id, kind, payload type, ordering key, status, attempts, set-aside reason
  and time (when set aside), last failure (type and message as stored), recorded time, source saga type and id, the
  saga instance a saga-scoped command belongs to, and the latest operator action (action, operator, reason, time).
  Payloads MUST be included only when one message is asked for by id.
- **FR-003**: Paging MUST return each matching message at most once across pages, even when messages change status
  between calls; it does not need to be a snapshot (as 015's listings).

**Redelivery**

- **FR-004**: Operators MUST be able to redeliver one set-aside message by id with an operator request (operator and
  reason). An applied redelivery makes the message unconsumed, due at once, with its attempt count reset to zero and
  its last failure kept, records the operator action with the message in the same write, and wakes the local relay.
- **FR-005**: A redelivery of a message that is not set aside MUST answer "not applied" with the reason (not found,
  wrong status with the current status) and change nothing.
- **FR-006**: Concurrent writes on one message MUST apply at most once; the others answer "not applied: wrong status".

**Discard**

- **FR-007**: Operators MUST be able to discard one set-aside message by id with an operator request. An applied
  discard marks it `CANCELLED`, records the operator action with it, and the message is never delivered again; it no
  longer counts as set aside.
- **FR-008**: A saga-scoped command that was reported to its sending saga when it was set aside MUST NOT cause a
  second report when discarded. Its redelivery MUST be refused, answering "not applied: sender reacted" and naming the
  saga instance, when the sending saga reacted to that command's failure: its compensation was started by that
  command's failure (trigger `COMMAND_FAILED` naming that command), or the instance ended `COMPENSATION_FAILED`
  because of it. When the report changed nothing (the instance was already terminal, e.g. `COMPLETED`, G-012-02, or its
  compensation had another trigger), the redelivery MUST be allowed. The check MUST read the sending instance in the
  same write as the redelivery, so a reaction committed concurrently is not missed. A refused message can still be
  discarded.
- **FR-009**: A discarded message MUST remain readable with its operator action at least until the retention sweep
  removes it, like any other cancelled message.

**Audit**

- **FR-010**: Every applied write MUST record action, operator, reason and time with the message, durable across
  restarts and visible through the listing; the latest action is shown, earlier actions on the same message are kept
  in the log only.
- **FR-011**: Every applied write MUST emit one structured log event (`saga.transport.message.redelivered`,
  `saga.transport.message.discarded`) naming message id, payload type, kind, ordering key, operator and reason; a
  "not applied" write MUST be logged at a lower level with its reason.
- **FR-012**: Every write MUST increment a counter `saga_forge.message.operations` with the action and the result
  (applied or the not-applied reason).

**Store contract**

- **FR-013**: The message store contract MUST gain operator-aware redelivery and discard of a set-aside message and the
  paged listing, with defaults that refuse for stores written before this feature, and MUST be covered by the shared
  message-store contract tests for the in-memory store and the Postgres store.
- **FR-014**: The Postgres store MUST persist the operator action through a new versioned migration (V8) with its
  upgrade script and schema snapshot; the existing rows MUST stay valid with no operator action.

**Actuator (starter)**

- **FR-015**: The starter MUST expose the listing and a single-message read as Actuator read operations, and redeliver
  and discard as write operations, on a dedicated message endpoint beside `sagas`; the `sagaforge` endpoint stays
  read-only.
- **FR-016**: Writes MUST follow the `sagas` endpoint's model: off unless the endpoint's Boot access is set to
  unrestricted, an authenticated principal required (its name is the operator; 401 without one), a non-blank reason
  required (400 otherwise); "not applied" answers 409 with the reason, "not found" 404.
- **FR-017**: Under Spring Modulith interop the endpoint MUST answer that message operations are not available.

**Testing support**

- **FR-018**: The saga test fixture MUST let a test redeliver and discard a set-aside message as an operator and expect
  a discarded command (beside `expectCommandSetAside`); Spring test mode MUST offer the same through its attached
  fixture.

**Documentation**

- **FR-019**: The guide, the starter README, the agent skill and `llms-full.txt` MUST describe the listing, both
  writes, the access model and the saga-scoped rule, replacing any advice to change `saga_message_store` by hand.

### Key Entities

- **Set-aside message**: a stored message in status `SET_ASIDE`, with its reason (`MAX_ATTEMPTS`, `FINAL_FAILURE`,
  unreadable), attempts, last failure and, when saga-scoped, its sending saga instance.
- **Operator action**: action (redelivered, discarded), operator, reason and time; the latest one is stored with the
  message.
- **Operator request**: 015's operator and reason, reused unchanged.
- **Operation result**: applied, or not applied with a reason (not found, wrong status, sender reacted, not supported), mirroring 015's
  repair result.
- **Message page**: a bounded list of listed messages with a continuation cursor.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: An operator can find a set-aside message and redeliver or discard it without database access: the
  adopter's SQL runbook (W17) can be deleted.
- **SC-002**: A redelivered message on the leading instance runs within one second of the applied answer, not after
  the relay's next poll.
- **SC-003**: Every applied write can be traced to an operator and a reason from the listing and from the log, with
  no exceptions across the contract tests of both stores.
- **SC-004**: A discarded message is delivered zero times across restarts and failovers in the contract and container
  tests.
- **SC-005**: With default settings, zero write operations are reachable over HTTP.
- **SC-006**: The whole build, container suites included, passes with the new contract cases for both stores.

## Assumptions

- Only set-aside messages can be redelivered or discarded; editing payloads, acting on consumed or unconsumed
  messages, and bulk operations over a query are out of scope (as G-015-05).
- Redelivery resets the attempt count, as `MessageStore.redeliver` already does (007 FR-023), so the message gets the
  full retry budget (or its 022 per-type budget) again.
- Discard reuses the `CANCELLED` status (017) rather than adding a status; retention removes discarded messages like
  other cancelled ones, after the retention period. The log line is the long-term audit record.
- Only the latest operator action is stored with a message; the full history of actions on one message lives in the
  logs. A message is rarely redelivered more than once.
- A saga-scoped command is always reported to its saga when set aside (012, including unreadable payloads whose
  identity names a saga), so a discard never needs to report it.
- One dedicated endpoint for message operations keeps the `sagaforge` endpoint's read-only contract and lets security
  teams grant access to it separately from saga repairs.
- Kafka transport and Modulith's registry are out of scope; a future Kafka transport decides its own operations.
- Constitution Principle I: Actuator and Spring stay in the starter; core gains no Spring type. Principle IV: no new
  storage or transport.
