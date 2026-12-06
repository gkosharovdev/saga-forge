# Implementation Plan: Message Operations

**Branch**: `023-message-operations` | **Date**: 2026-12-06 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `specs/023-message-operations/spec.md`

## Summary

Operators list, redeliver and discard set-aside messages without SQL, with who and why recorded. Core gains a
transport-agnostic operator API, `core.operations.MessageOperations` (`list`, `find`, `redeliver`, `discard`), with
`MessagePage`/`MessageCursor`, `OperatorAction` and the sealed `MessageOperationResult`. `MessageStore` gains
operator-aware `redeliver`/`discard` that decide and write while holding the row, and `find`, and `MessageQuery` gains `kind`
and a keyset cursor. Redelivering a saga-scoped command is decided by a fact stored when it was set aside: the runtime
now tells the transport, inside the reaction's transaction, whether the sending saga reacted
(`CommandFailureReaction`), and a redelivery of a `SENDER_REACTED` (or legacy, unknown) command is refused; a discard
never reports again. Discard reuses `CANCELLED` and keeps a keyed id from being revived (021). Postgres V8 adds six
columns. The in-memory transport's `MessageStoreQueries` implements `MessageOperations`, signals the relay, logs and
counts each write. The starter adds a `sagamessages` Actuator endpoint with the `sagas` endpoint's access model. The
fixture keeps given-up commands and offers `messages()`, `whenMessageOperator` and `expectCommandDiscarded`.
Research: [research.md](research.md).

## Technical Context

**Language/Version**: Java 21 (`maven.compiler.release` 21; CI also on JDK 25)

**Primary Dependencies**: core none; transport `opentelemetry-api` 1.62.0 (existing); Postgres plain JDBC and Jackson 3
(existing); starter Spring Boot 4.1 Actuator (existing, optional). No new dependency.

**Storage**: Postgres V8 `V8__message_operations.sql`: `saga_message_store` gains `set_aside_at`, `sender_reaction`,
`operator_action`, `operator_name`, `operator_reason`, `operator_at` (nullable; CHECK: operator columns all or none);
`schema.sql`, `schema-upgrade-023.sql`, `schema-levels/V8.json`. `InMemoryMessageStore` (transport test-jar) follows.

**Testing**: JUnit 5, AssertJ, `MessageStoreContract` (new operator cases, run for the in-memory and Postgres stores),
`TransportAcceptanceSuite` (redelivery wakes the relay; discard survives restart), Testcontainers Postgres under
`-Pcontainer-tests` (concurrent writes, keyed revival blocked, V8 snapshot and migration), runtime unit tests for the
reaction passed per path, `OutboxCommandFailureParityTest` (fixture vs relay refusal), `ApplicationContextRunner` and a
Spring example container test for the endpoint (G-008-04).

**Target Platform**: JVM library, any server runtime.

**Project Type**: multi-module Maven library.

**Performance Goals**: operator writes lock and update one row; the listing uses the primary key for its
cursor. No cost on the delivery path beyond writing `set_aside_at` and `sender_reaction` with a set-aside.

**Constraints**: public API changes additive (compatibility constructors for `StoredMessage` and `MessageQuery`;
SPI defaults throw `UnsupportedOperationException` so older stores compile); writes off by default over HTTP; never
deliver a discarded message; never redeliver a command whose sender reacted.

**Scale/Scope**: core (7 new types, 5 changed), runtime (`CommandFailureHandler` and the works it runs pass the
reaction), transport (`MessageStoreQueries`, `Relay`, instrumentation), Postgres (V8, store), starter (endpoint and its
configuration, `MessageOperations` bean), fixture and Spring test mode, Spring example test, guide, design.md
Property 54.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Principle | Check | Result |
|---|---|---|
| I. Zero-Dependency Core | `MessageOperations`, `MessagePage`, `MessageCursor`, `OperatorAction`, `MessageOperationResult`, `MessageRejection`, `CommandFailureReaction` use the JDK only. Actuator stays in the starter. | Pass |
| II. Annotation-Driven | No annotation or orchestration glue: operator actions are an operations API and an SPI extension, as 015's repairs. | Pass |
| III. Formal Spec Conformance | Property 54 (operator writes on messages) added to `.kiro/specs/saga-forge-framework/design.md`; Properties 35 and 39 (outbox command, failure feedback) and 51 (keyed ids) re-run; no scanner rule changes. | Pass |
| IV. Explicit, Narrow Scope | No new storage or transport; Kafka recorded as G-023-04; Modulith's registry out (G-023-05). | Pass |
| V. Documentation Hierarchy | Guide pages (operations, outbox), limitations, starter README, `docs/agents`, `llms-full.txt`, `docs/architecture.md` operations paragraph. | Pass |
| Workflow: composition over inheritance | `MessageStoreQueries` delegates to `MessageStore` and `Relay`; the endpoint holds a `Supplier<MessageOperations>`; one sealed result hierarchy (value variants, allowed). | Pass |
| Workflow: test an abstraction first | `MessageOperations` has two implementations (transport, fixture) and three callers (endpoint, fixture tests, transport tests); `CommandFailureReaction` has a producer (runtime) and two consumers (relay, fixture). | Pass |
| Workflow: recognisable names | Rated below. | Pass |
| Workflow: design skills before class design | `effective-java`, `clean-code-java`, `solid-design-review` proposed for `/speckit-implement`; applied in [data-model.md](data-model.md#design-review). | Pass (proposed) |

### Names and their familiarity

| Name | Shape | Familiarity | Reference |
|---|---|---|---|
| `MessageOperations` | operator API | high | `SagaOperations` (015), Spring `JmsOperations`/`KafkaOperations` |
| `redeliver` / `discard` | operations | high | RabbitMQ/SQS dead-letter "redrive", NServiceBus `retry`/`delete` failed messages, Axon DLQ `process`/`evict` |
| `MessagePage`, `MessageCursor` | values | high | `SagaInstancePage`/`PageCursor` (015), keyset pagination |
| `OperatorAction` | value | high | audit "action by operator", 015's `OperatorRequest` |
| `MessageOperationResult` (`Applied`/`NotApplied`) | sealed result | high | 015's `RepairResult` |
| `MessageRejection` | enum | medium | parallels 015's `RepairRejection` |
| `CommandFailureReaction` | SPI enum | medium | descriptive; read only by transports and diagnostics |
| `sagamessages` | Actuator id | medium | Boot ids are lowercase alphanumerics; parallels `sagas` |

Post-design re-check (after data-model and contracts): all rows still pass. One accepted [ISP] note in the data
model: `MessageStore` grows four defaulted methods (a `setAside` overload, `find`, `redeliver`, `discard`); splitting an `OperatorMessageStore` interface was
weighed and rejected (a store would implement both anyway, and the contract suite covers one type).

## Project Structure

### Documentation (this feature)

```text
specs/023-message-operations/
├── spec.md
├── plan.md              # this file
├── research.md          # R1 to R11, gaps G-023-01 to G-023-07
├── data-model.md        # types, columns, state transitions, design review
├── quickstart.md        # validation runs
├── contracts/
│   ├── message-operations-api.md
│   ├── message-store-spi.md
│   ├── command-failure-reaction.md
│   └── actuator-endpoint.md
├── checklists/requirements.md
└── tasks.md             # /speckit-tasks (not created here)
```

### Source Code (repository root)

```text
saga-forge-core/src/main/java/io/github/gkosharovdev/sagaforge/core/
├── operations/MessageOperations.java, MessagePage.java, MessageCursor.java, MessageListing.java   # new
├── operations/OperatorAction.java, OperatorActionKind.java                                       # new
├── operations/MessageOperationResult.java, MessageRejection.java                                 # new
├── spi/CommandFailureReaction.java                                                               # new
├── spi/CommandReceiver.java          # receiveFailure overload with the reaction
└── spi/store/MessageStore.java (setAside with reaction, redeliver/discard with OperatorAction),
    MessageQuery.java (kind, afterPosition), StoredMessage.java (setAsideAt, senderReaction, operatorAction)

saga-forge-runtime/src/main/java/.../runtime/internal/
└── CommandFailureHandler.java, StartCompensation.java, RecordCompensationCommandFailure.java,
    ReportCommandFailure.java, HandleCommand.java   # pass the reaction to the set-aside callback

saga-forge-transport-inmemory/src/main/java/.../transport/inmemory/
├── MessageStoreQueries.java          # implements MessageOperations
└── internal/Relay.java (reaction to setAside), TransportInstrumentation.java (counter, logs)
saga-forge-transport-inmemory/src/test/java/.../InMemoryMessageStore.java, MessageStoreContract.java,
    TransportAcceptanceSuite.java

saga-forge-storage-postgres/src/main/
├── java/.../PostgresMessageStore.java   # columns, operator writes, cursor, revival guard
└── resources/.../migration/V8__message_operations.sql, schema.sql, schema-upgrade-023.sql, schema-levels/V8.json

saga-forge-spring-boot-starter/src/main/java/.../spring/
├── actuator/SagaMessagesEndpoint.java, SagaMessagesEndpointConfiguration.java   # new
├── transport/InMemoryTransportConfiguration.java  # MessageOperations bean (not under interop)
└── META-INF/spring/…AutoConfiguration.imports

saga-forge-test/src/main/java/.../test/
├── SetAsideCommands.java, FixtureMessageOperations.java   # new, package-private
└── LoopBackTransport.java, SagaFixture.java, Then.java, CommandSetAside.java, InMemorySagaInfrastructure.java
saga-forge-spring-boot-test/          # nothing new: the attached fixture carries messages()

saga-forge-example-spring/            # container test: set aside, list, redeliver, discard over HTTP
docs/guide/                           # operations page "Set-aside messages", outbox recipe, limitations
.kiro/specs/saga-forge-framework/design.md   # Property 54
.specify/memory/memory.md             # close G-ADOPT-16; add G-023-01..07
```

**Structure Decision**: the existing multi-module layout; no new module. The operator API sits beside
`SagaOperations` in `core.operations`; Spring stays in the starter.

## Implementation order (for /speckit-tasks)

1. Core: `OperatorAction(Kind)`, `MessageRejection`, `MessageOperationResult`, `MessageCursor`, `MessageListing`,
   `MessagePage`, `MessageOperations`; `CommandFailureReaction`; `StoredMessage`/`MessageQuery` additions; SPI
   defaults on `MessageStore` and `CommandReceiver`.
2. Transport test-jar: `InMemoryMessageStore` and `MessageStoreContract` operator cases (written first, failing).
3. Runtime: the reaction per path (unit tests for each row of research R1).
4. Transport: relay passes the reaction; `MessageStoreQueries implements MessageOperations`; signal, logs, counter;
   acceptance cases. MVP for US1–US3 on the in-memory store.
5. Postgres: V8, schema, upgrade script, snapshot; store methods; revival guard; container contract and concurrency
   cases.
6. Starter: `MessageOperations` bean, `sagamessages` endpoint and configuration, interop answer; context-runner tests
   for access, 401/400/404/409/503 (US4).
7. Fixture and Spring test mode: register, `messages()`, `whenMessageOperator`, `expectCommandDiscarded`, parity case
   (US5).
8. Spring example container test; guide, starter README, `docs/agents`, `llms-full.txt`, architecture, design.md
   Property 54, CHANGELOG, AGENTS.md status, memory.md.

## Complexity Tracking

No constitution violations to justify. Two refinements of the spec, both recorded in research: the listing is in
append order (R6; the spec was amended), and saga-scoped messages set aside before V8 cannot be redelivered (R2,
G-023-01), which follows from FR-008 with no stored reaction.
