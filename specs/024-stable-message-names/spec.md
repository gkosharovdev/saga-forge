# Feature Specification: Stable Message Names

**Feature Branch**: `024-stable-message-names`

**Created**: 2026-12-08

**Status**: Implemented

**Input**: booking-service SF-28 (closes G-ADOPT-21): a command's fully qualified class name is part of its persisted
identity, so moving the class orphans pending deadlines, breaks keyed deduplication and makes stored messages
unreadable. Proposal: a `name` attribute on commands and events, defaulting to the class name, a name→class registry
for reading, startup refusal of duplicate names; asks whether sagas need it and whether jMolecules needs its own way.

## Context

Checked on `master` (a4c0fee), Saga Forge stores or hashes a Java class name in these places:

| Value | Where |
|---|---|
| Command type | hashed by `CommandId.of`/`keyed`, `ScheduledCommandId.of`; `CommandId.commandType` in `saga_message_store.command_id`, `CommandFailed`, `CompensationTrigger.commandType`, `OutcomeTrigger.commandType` |
| Payload type | `saga_message_store.payload_type` (read back with `Class.forName`) |
| Event type | `payload_type`, `CompensationTrigger.eventType` |
| Saga type | `saga_instance.saga_type`, `saga_message_store.source_saga_type`, `DeadlineReached.sagaType`, outcome events' `sagaType` |
| Aggregate class | ordering keys of events, `touched_aggregates` in history |
| Exception class | `failure_cause_type`, `failure_causes`, `last_failure` |
| Step method name | `saga_instance.steps`, history, outcomes, hashed into a step's `CommandId` |

SF-28 listed the first two rows; the others are what it missed.

## User Scenarios

### US1: An unchanged application upgrades without a data change (P1)
An application that declares no `name` computes the same `CommandId`, `ScheduledCommandId`, payload types and saga
types as before. **Test**: `StableCommandNameTest.unchangedCommandKeepsPre024Ids`, `StableSagaNameTest.unchangedSaga`.

### US2: A command class moves (P1)
The moved class declares its old class name as `@Command(name)`. A deadline the old class scheduled is cancelled and
rescheduled through `ScheduledCommandId.of(Moved.class, key)`, a keyed re-send is deduplicated against the old row, and
the old row is read and handled as the moved class. **Test**: `MovedCommandPostgresContainerTest`.

### US3: A saga class moves (P2)
`@Saga(name = "<old class name>")` resumes instances stored before the move. **Test**: `StableSagaNameTest`.

### US4: Two types claim one name (P1)
Startup fails, naming both types and the name. **Test**: `StableNameRulesTest`, `StableSagaNameTest`.

### US5: jMolecules events carry their own names (P3)
jMolecules' `@DomainEvent(namespace, name)` names the event when the host opts in. **Test**: `JMoleculesEventNamesTest`.

## Functional Requirements

- **FR-001**: `@Command`, `@DomainEvent` and `@Saga` gain `String name() default ""`; empty means the fully qualified
  class name.
- **FR-002**: A declared name is 1 to 255 characters with no whitespace or control character (R35).
- **FR-003**: `CommandId.of`, `CommandId.keyed` and `ScheduledCommandId.of` hash the command's name; `commandType` is the
  name. With no declared name the values are identical to 0.7.x.
- **FR-004**: The transport stores the name as `payload_type` and as the command ordering key; the runtime stores the
  saga's name as `saga_type` and `source_saga_type`, and the event's name in `CompensationTrigger.eventType`.
- **FR-005**: `MessageTypes` resolves a stored payload type: a declared name to its type, any other value as a class
  name. A value that resolves to neither makes the message unreadable (set aside), never a crash.
- **FR-006**: Vocabularies may name events (`DomainTypeResolver.messageName`); commands are named only by Saga Forge's
  `@Command(name)`, because the static id factories see only the built-in vocabulary.
- **FR-007**: Names are unique among commands and events, a named type also reserving its own class name, and among
  sagas (R36); vocabularies that name one type agree (R30).
- **FR-008**: The starter registers one `MessageTypes` bean (model, named messages in the scanned packages,
  contributors) and hands it to `PostgresMessageStore` and `ModulithMessageStore`; duplicates fail startup.
- **FR-009**: `saga-forge.jmolecules.event-names` (default `false`) makes the jMolecules vocabulary read event names.
- **FR-010**: A command retry budget is looked up by the stored name, then by class name.
- **FR-011**: The fixture stores and resolves by name like the transport.
- **FR-012**: The guide has a "Renaming or moving a message type" section listing what is safe, what needs `name` and
  what needs a migration.

## Out of Scope
Aliases (G-024-01), `@SagaStep(name)` (G-024-02), a startup check of stored payload types (G-024-06), schema changes.

## Success Criteria
- **SC-001**: All tests named above pass, with the container suites.
- **SC-002**: No existing test asserting ids or stored types changes its expectation.
