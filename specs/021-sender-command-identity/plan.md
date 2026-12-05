# Implementation Plan: Sender-Supplied Command Identity

**Branch**: `021-sender-command-identity` | **Date**: 2026-12-03 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `specs/021-sender-command-identity/spec.md`

## Summary

A sender passes an `IdempotencyKey` with `CommandGateway.send(command, key)` or `schedule(command, at, key)`. The
command's `CommandId` and its stored message id become a name-based UUID over the command type and the key
(`CommandId.keyed`), so the same key from any sender, process or redelivery gives the same identity, and a handler has
one idempotency path. The message store gains `appendIfAbsent`, which stores nothing for an id it still retains (in
Postgres `ON CONFLICT (message_id) DO NOTHING`, on the existing `UNIQUE` column, so no migration). A dropped duplicate
is logged and counted, never an error. `reschedule(handle, at)` moves a pending scheduled command;
`ScheduledCommandId.of(type, key)` gives the handle from the key, so cancel and reschedule by key reuse the existing
`cancel`. Inside a saga step a keyed identity keeps the saga scope (`inStep`), so 012's failure feedback is unchanged.
The in-memory transport, the Modulith interop store, the fixture and the Spring test mode follow. Research:
[research.md](research.md).

## Technical Context

**Language/Version**: Java 21 (`maven.compiler.release` 21; CI also on JDK 25)

**Primary Dependencies**: none new. Core stays dependency-free; runtime and transport use `opentelemetry-api` 1.62.0
(existing); Postgres uses plain JDBC and Jackson 3 (existing); the starter uses Spring Boot 4.1 and Spring Modulith
(existing, optional).

**Storage**: Postgres `saga_message_store` (existing `UNIQUE (message_id)`; no schema change); in-memory test stores.

**Testing**: JUnit 5, AssertJ, jqwik (Property 51), Testcontainers Postgres under `-Pcontainer-tests`, ArchUnit
(`UnitOfWorkBoundaryTest` stays green), `MessageStoreContract` in the transport test-jar.

**Target Platform**: JVM library, any server runtime.

**Project Type**: multi-module Maven library.

**Performance Goals**: a keyed append costs one statement per keyed entry (usually one per unit of work); unkeyed
appends are unchanged.

**Constraints**: unkeyed identities and behaviour unchanged (SC-005, FR-013); no schema change (FR-017); public API
changes are additive (new defaults, a secondary `CommandId` constructor); key values are deterministic across releases
(golden test).

**Scale/Scope**: core (3 types changed, 1 new), runtime (gateway, unit of work), transport (appender, relay, test
stores), Postgres store and codec, starter (Modulith store, one outbox decorator), spring-boot-test (one outbox
decorator), fixture (loop-back transport), guide recipe, Property 51.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| Principle | Check | Result |
|---|---|---|
| I. Zero-Dependency Core | `IdempotencyKey`, `CommandId.keyed` (JDK `UUID` only) and the SPI method additions are in core with no new dependency; SQL, Modulith and telemetry stay in their modules. The SPI stays storage- and transport-agnostic: "append if absent" and "reschedule" are expressed over message ids and transactions, not Postgres features. | Pass |
| II. Annotation-Driven | The key is a call argument (spec D7): one command type is sent by several senders with different keys, so it cannot be an annotation attribute. No annotation changes; no third-party alias; sagas stay declarative. The new methods are framework-owned extension of `CommandGateway`, which steps already use. | Pass (justified call argument) |
| III. Formal Spec Conformance | Property 51 is added to `.kiro/specs/saga-forge-framework/design.md` (R13); Properties 29 (retry), 35 (outbox commands), 39 (command failure feedback) and 47 are re-run unchanged; no annotation semantics or validation rules change. Speckit flow followed. | Pass |
| IV. Explicit, Narrow Scope | No new storage or transport; Postgres, in-memory and the existing Modulith interop store only. Kafka's handling is recorded as a gap (G-021-04). | Pass |
| V. Documentation Hierarchy | Guide recipe, `docs/agents` and `llms-full.txt` updated (FR-020); `docs/architecture.md` gains a short "Command identity" paragraph; vocabulary: Command, Policy, Saga, Step used as defined. | Pass |
| Workflow: composition over inheritance | No new class or class hierarchy beyond one record; decorators forward the new method by delegation. | Pass |
| Workflow: test an abstraction first | No new interface or SPI type. The new SPI methods each have a concrete caller (`LogAppender`, `EngineCommandGateway`, `Relay`) and a contract test against two stores (in-memory, Postgres). | Pass |
| Workflow: recognisable names | Rated in the table below. | Pass |

### Names and their familiarity

| Name | Shape | Familiarity | Reference |
|---|---|---|---|
| `IdempotencyKey` | value object | high | Stripe `Idempotency-Key`, IETF draft `Idempotency-Key` header, AWS `ClientToken` |
| `CommandId.keyed(...)` | static factory | high | name-based identity, as `UUID.nameUUIDFromBytes` |
| `appendIfAbsent` | store operation | high | `Map.putIfAbsent`, SQL `INSERT ... ON CONFLICT DO NOTHING`, "insert if not exists" |
| `reschedule` | gateway/store operation | high | `ScheduledExecutorService` vocabulary, Quartz `rescheduleJob`, Axon `DeadlineManager` |
| `ScheduledCommandId.of(type, key)` | static factory | high | Effective Java Item 1 naming |
| `inStep(...)` | copy-with method | medium | "with-er" on immutable values (`java.time` `withX`); named for the saga vocabulary "Step" |

Post-design re-check (after data-model and contracts): all rows still pass. The design review in
[data-model.md](data-model.md#design-review-effective-java-clean-code-java-solid-design-review) records one accepted
[LSP] concern (default SPI methods that throw, as in 017) and no Blockers.

## Project Structure

### Documentation (this feature)

```text
specs/021-sender-command-identity/
├── spec.md
├── plan.md              # this file
├── research.md          # R1 to R14
├── data-model.md        # types, states, design review
├── quickstart.md        # validation runs
├── contracts/
│   ├── gateway-and-identity.md
│   ├── message-store-append-if-absent.md
│   └── fixture-and-spring-test.md
├── checklists/requirements.md
└── tasks.md             # /speckit-tasks (not created here)
```

### Source Code (repository root)

```text
saga-forge-core/src/main/java/io/github/gkosharovdev/sagaforge/core/
├── command/IdempotencyKey.java              # new
├── command/CommandId.java                   # keyed component, keyed(), inStep()
├── command/ScheduledCommandId.java          # of(type, key)
├── command/CommandGateway.java              # send/schedule with key, reschedule
├── spi/Outbox.java                          # reschedule
└── spi/store/MessageStore.java              # appendIfAbsent, reschedule

saga-forge-runtime/src/main/java/.../runtime/internal/
├── EngineCommandGateway.java, CommandIds.java, UnitOfWork.java, BoundUnitOfWork.java
└── Diagnostics.java, SagaInstrumentation.java

saga-forge-transport-inmemory/src/main/java/.../transport/inmemory/
├── InMemoryTransport.java
└── internal/LogAppender.java, Relay.java, TransportInstrumentation.java
saga-forge-transport-inmemory/src/test/java/.../support/
└── MessageStoreContract.java, InMemoryMessageStore.java, PausingMessageStore.java

saga-forge-storage-postgres/src/main/java/.../storage/postgres/
└── PostgresMessageStore.java, PayloadCodec.java

saga-forge-spring-boot-starter/src/main/java/.../spring/
├── modulith/ModulithMessageStore.java
└── events/ApplicationEventPublishingOutbox.java
saga-forge-spring-boot-test/src/main/java/.../spring/test/TransactionAwareOutbox.java
saga-forge-test/src/main/java/.../test/LoopBackTransport.java, ScheduledMessages.java

saga-forge-example-spring/                    # a keyed policy and its context test (SC-004)
docs/guide/                                   # recipe "Sending a command from a policy", limitations
.kiro/specs/saga-forge-framework/design.md    # Property 51
.specify/memory/memory.md                     # G-021-01 to G-021-05, G-ADOPT-06/-09 closed, G-020-09 narrowed
```

**Structure Decision**: the existing multi-module layout; every change lands in the module that already owns the type.
No new module.

## Implementation order (for /speckit-tasks)

1. Core: `IdempotencyKey`, `CommandId` (keyed, golden values), `ScheduledCommandId.of`, gateway and SPI defaults.
2. Store contract cases in `MessageStoreContract`; `InMemoryMessageStore`/`PausingMessageStore`; Postgres
   `appendIfAbsent`/`reschedule`, codec `keyed` (container suite).
3. Transport: `LogAppender` split and duplicate report, `Relay`/outbox `reschedule`, counter.
4. Runtime: gateway keyed send/schedule/reschedule, in-step identities, per-unit-of-work keyed skip (D5), span attribute.
5. Property 51 test; 012 failure-feedback test with a keyed in-step command.
6. Fixture and Spring test mode; Modulith store; starter decorator.
7. Example policy, guide recipe, limitations, `docs/agents`, `llms-full.txt`, architecture paragraph, CHANGELOG,
   AGENTS.md status, memory.md gaps.

Steps 1 to 3 are the MVP for US1; 4 completes US2 and US3; 6 is US4.

## Complexity Tracking

No constitution violations to justify. The one accepted design concern (default SPI methods that throw
`UnsupportedOperationException`) follows the precedent of `CommandGateway.schedule`/`cancel` and `Outbox.cancel` (017)
and is recorded in the data model's design review.
