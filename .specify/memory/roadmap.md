# Saga Forge Roadmap: next features

**Date**: 2026-11-19, updated 2026-11-24 after 011, 2026-11-26 after 015, 2026-11-27 after the 0.5.0 assessment,
2026-12-02 after the 060 migration findings | **Input**: booking-service feedback on 0.1.0
(`booking-service/specs/060-saga-forge-migration/saga-forge-feedback.md`), its 0.5.0 assessment
(`saga-forge-0.5.0-assessment.md`, SF-14 to SF-18) and its 0.6.0 migration (SF-21 to SF-24, issues #34 to #37) |
**Register**: gap IDs refer to
`.specify/memory/memory.md`

This file turns adopter feedback into feature briefs that `/speckit-specify` can start from. Each brief is written in
generic saga-engine terms. The booking-service is evidence that the gap is real, not the shape of the solution.

## Genericity test

A proposal goes on the roadmap only if all of these hold:

1. **Recognised need.** Mature saga or process-manager engines (Axon, MassTransit, NServiceBus, Temporal, Eventuate)
   have it, or it follows from Saga Forge's own guarantees (outbox, compensation, at least once).
2. **No domain vocabulary.** Names, payloads and defaults say nothing about bookings, payments or any provider.
3. **Fits the constitution.** Core keeps zero framework dependencies (Principle I). The model stays annotation-driven
   (Principle II). Third-party integrations (Spring, jMolecules, Flyway) live in their own module or in the starter.
4. **Stays in scope.** No storage or transport beyond Postgres/MySQL/MongoDB and Kafka/in-memory (Principle IV) unless
   the user decides otherwise.

## Verdict per proposal

The feedback's numbers (SF-n, W-n) are kept so the adopter can trace them.

| Feedback | Verdict | What is kept | What is cut or changed, and why |
|---|---|---|---|
| SF-1 outcome events | **Accept, P1** | Framework events when a saga completes, fails or is compensated, written in the terminal write's transaction, delivered through the outbox. | `@OnSagaFailed` hooks deferred: a policy or another saga reacting to the event covers it without a second callback model. |
| SF-2 per-step boundary / command outcomes | **Accept (b), P1** | Outbox commands report a final or exhausted failure back to the sending instance, which compensates. | (a) "commit before next step" is deferred: with (b), a step that needs its own commit puts its risky work in an outbox command. One mechanism, not two. |
| SF-3 jMolecules, event harvesting | **Accept, narrowed, P2** | A core marker SPI plus a separate `saga-forge-jmolecules` module. A harvesting SPI for events held on aggregates (Spring Data `@DomainEvents` support in the starter). | Fluent `SagaModelCustomizer` registration cut (Principle II). "Handler returns `List<?>` of events" cut: a second recording style for the same thing. |
| SF-4 one bus with Spring Modulith | **Accept, P1** | `EventPublisher` inside a Spring transaction publishes like recorded events; an opt-in inbound route from `ApplicationEventPublisher`; recorded events also reach other saga types (G-ENG-24). | Deprecating `ApplicationEventBridge` is a spec decision, not assumed. |
| SF-5 operations API | **Accept, P1** | Query and repair API in the runtime, Actuator adapter in the starter, every action in the lifecycle history, status gauges. | "Retry from the failed step" needs the triggering event. Where it comes from is a spec question (see brief). |
| SF-6 multi-instance | **Accept (b) first, P1** | Active/standby relay with a lease, shown in health. | Partitioned leasing (true scale-out) left to the Kafka transport, or a later spec. |
| SF-7 versioned migrations | **Accept, P2** | Flyway-compatible resources in their own location, a startup `validate` mode. | Liquibase only if someone asks: one tool first. |
| SF-8 failure-text redaction | **Deferred** (user, 2026-11-20; G-ADOPT-03) | `FailureMessageRedactor` SPI, a length cap, a switch to store the cause type only. | No provider-specific default patterns (no "Stripe keys"). The default is a length cap plus a few generic credential shapes. |
| SF-9 deterministic `CommandId` | **Accept, raised to P1** (2026-11-27, with SF-15) | A sender-supplied idempotency key: `CommandId.derived(...)` and `send`/`schedule` overloads that take it. | Deriving the id from the delivered message is dropped: a Spring Modulith listener's publication id never reaches Saga Forge, so the sender must supply the key. |
| SF-10 metadata and MDC | **Accept, generalised, P2** | A metadata map captured at start, stored, carried on messages and restored around handlers. | No `initiator`/`InitiatorType` field: that is one application's key in the map. MDC restore lives in the starter (core uses `System.Logger`, G-010-04). |
| SF-11 deadlines and scheduled commands | **Accept, P2 (large)** | Durable due-at messages in the message store, deadlines on saga steps, cancelled when the saga ends. Also closes durable retry backoff. | None. Deadline syntax must be annotation-driven. |
| SF-12 Spring tests without Postgres | **Accept, needs a scope decision, P2** | Run the real engine in a Spring context over in-memory plug-ins. | In-memory *storage* is a new storage kind (Principle IV): it must stay test-scope, shipped from `saga-forge-test`, never a production option. Needs the user's yes. |
| SF-13 extra associations | **Accept, P3** | Add an association from a step. | It goes on `SagaLifecycle` (process state), not `SagaContext` (business values). |
| SF-14 classify failures by exception type | **Accept, P1** (022) | A `FailureClassifier` SPI consulted before the marker walk, configurable without touching domain types; a starter adapter for Resilience4j's exceptions. | `@CommandHandler(finalOn = ...)` attributes cut: jMolecules' `@CommandHandler` is not Saga Forge's, and one classifier is one place to look. |
| SF-15 keyed scheduled commands | **Accept, P1** (021, with SF-9) | `schedule(command, at, key)` with schedule-if-absent, `reschedule` and `cancel` by key. | None. Same root cause as SF-9, one feature. |
| SF-16 per-command retry budget | **Accept, P1** (022) | A retry budget per outbox command type, reusing `@RetryPolicy` on `@Command(delivery = OUTBOX)` or a per-type property. | None. |
| SF-17 inbound route inside a unit of work | **Accept, doc** (G-DOC-05) | State in the guide what the inbound route does inside a saga unit of work and inside an outbox command's unit of work. | Confirm the outbox-command case in code first. |
| SF-18 documentation fixes | **Accept, doc** (G-DOC-05, G-DOC-03) | `SagaStatus` rename note; D2 and D3 as rules; service handlers not harvested. | The version heading is fixed by the release workflow. |
| Resilience4j interplay (user, 2026-11-27) | **Accept, P1** (022, G-ADOPT-11) | Division of labour documented: Resilience4j for timeouts, breakers and bulkheads around the outside call; Saga Forge for durable retries and the final decision. Starter adapter classifies `CallNotPermittedException`/`BulkheadFullException` transient. | No mapping of `ignoreExceptions` to final; no alias of Resilience4j annotations. |
| SF-19 the domain exception's type in a command failure | **Accept, P1** (022, G-ADOPT-12) | Record the cause chain's types, or the type that decided the classification, beside `causeType`. | None. Until then, a handler that records a business rejection as a domain event needs no wrapper at all. |
| SF-20 non-saga outbox command failures reported | **Accept, P1** (022, G-ADOPT-13) | A framework event for a non-saga outbox command that fails for good, delivered like outcome events, carrying 021's sender key. | None. |
| SF-21 model collection fails on a stale library bean (#34) | **Accept, bug, patch 0.6.1** (G-ADOPT-14) | A `LinkageError`/`TypeNotPresentException` from a bean type outside the scanned packages means "not a model class", logged with bean and type; inside them startup still fails naming the class. | Restricting the bean loop to the scan packages: 008 FR-002 finds handler beans registered outside them, so that would break hosts. |
| SF-22 set-aside turns root health `DOWN` (#35) | **Accept, bug (wrong default), patch 0.6.1, P1** (G-ADOPT-15) | A custom status (proposed `ATTENTION`) with the `setAside` detail; the root stays `UP` because Spring Boot ignores statuses not in its order, as for `DEGRADED`. Hosts opt back in with Boot's status order and HTTP mapping. | A Saga Forge property for it: Boot's own properties already express the opt-in. Registering into the `readiness` group: readiness should not depend on business state either. |
| SF-23 no operator route to redeliver (#36) | **Accept, feature 023, P2** (G-ADOPT-16) | Message operations: list set-aside messages, redeliver, discard, with the operator recorded, through Actuator with Boot's access model like 015's `sagas` endpoint. | The issue's `saga-forge.actuator.write-operations` property: the starter already uses `management.endpoint.<id>.access` and a principal for writes (015). Bulk redelivery (as G-015-05). |
| SF-24 outbox handler holds a transaction during a remote call (#37) | **Documentation now; probe in 022; API deferred** (G-ADOPT-17) | Recipe 4 states the handler runs in a transaction and what it holds (one connection per busy worker, bounded by `workers`); 022 tests a lazily connecting `DataSource` for service handlers. | `@CommandHandler(transaction = NONE)` rejected: it separates the consumed mark from the handler's writes. A two-phase handler deferred until an adopter shows connection pressure; it would change Properties 14/15. |
| `FailureCategory` taxonomy (§2) | **Reject** | | Categories such as `BUSINESS_REJECTION` or `AUTHORIZATION` are application semantics. `causeType` plus `FailureClassification` lets the client map them. |
| D1 to D5 documentation | **Accept now** | Doc fixes, no spec needed (G-DOC-03). | |

## Answers to the adopter's questions

1. **SF-2: (a) or (b)?** (b). A command is already the unit that crosses a transaction in Saga Forge (`OUTBOX`
   delivery, 007). Reporting its failure back completes that model, and it is also the way to make a remote call from a
   saga. (a) would add a second boundary concept.
2. **SF-4: one bus?** Yes. With Modulith interop the publication registry is the one outbox. Whether
   `ApplicationEventBridge` stays is decided in feature 014. The direction is to make it unnecessary. Revised
   2026-11-26: deadlines need Saga Forge's own log, so booking-service runs two logs; 014 is rescoped to "publish
   once" (see its brief).
3. **SF-6: multi-node story for the in-memory transport?** Active/standby: correct with any number of replicas and safe
   for rolling deploys, but only one node relays. Scale-out delivery is the Kafka transport's job. The engine side is
   already database-locked (`findByIdAndLock` is the first storage call of every unit of work). The single-instance
   limit is the relay's (G-007-09).
4. **SF-1 and SF-5: core or Spring?** Core and runtime. Event types and the operations API sit in core/runtime, and the
   Actuator endpoints and Spring wiring are adapters in the starter.

## Feature order

Numbers are proposed `specs/NNN-*` directories. They are ordered by what removes the most adopter workarounds without
building on unfinished work.

| # | Feature | From | Closes | Removes (adopter) | Priority |
|---|---|---|---|---|---|
| 011 | Saga outcome events, `COMPENSATION_FAILED` rename, one unit of work (**done**, PR #18) | SF-1 | G-ADOPT-01, G-011-02 | W1, W2 | P1 |
| 012 | Outbox command failure feedback (**done**, `specs/012-outbox-command-failure-feedback`) | SF-2(b) | new G-ADOPT-02 | W3, W4 | P1 |
| 013 | Active/standby relay (**done**, `specs/013-active-standby-relay`) | SF-6 | G-007-09 | W9 | P1 |
| 014 | Publish once: Spring events reach sagas, saga events reach Spring (**done** 2026-11-26, `specs/014-publish-once`; container suites pending, G-014-06) | SF-4 | G-008-03, G-ENG-24 | W7, W8 | P1 |
| 015 | Saga operations: query, repair, recovery (**done** 2026-11-26, `specs/015-saga-operations`, without retry) | SF-5 | G-006-03, G-008-02, G-006-05, G-ENG-05, G-013-05 | W10 | P1 |
| 015b | Retry a failed saga from its failed step (split from 015; after 014 and 016) | SF-5 | new G-015-01 | W10 (rest) | P1 |
| 016 | Marker SPI and jMolecules adapter (done 2026-11-27) | SF-3 | new G-ADOPT-04, G-002-04 | W5, W6 | P2 |
| 017 | Durable scheduling: deadlines and scheduled commands (**done**, `specs/017-saga-deadlines`, taken ahead of 013); durable backoff left to a later spec | SF-11 | G-ENG-25 (G-005-01, G-005-02 still open) | W16 | P2 |
| 018 | Versioned schema migrations (**done** 2026-11-27, `specs/018-versioned-schema-migrations`) | SF-7 | G-003-25 | — (W11 was attributed to booking-service in error: it never adopted Saga Forge) | P2 |
| 019 | Process metadata propagation (**done** 2026-11-27, `specs/019-process-metadata`; W15 is a reported need: booking-service never adopted Saga Forge) | SF-10 | new G-ADOPT-05, G-010-04 (partly) | W15 | P2 |
| 020 | Spring context tests without a database (**done** 2026-11-30, `specs/020-spring-context-tests`) | SF-12 | G-009-01 | W12 | P2 |
| 021 | Sender-supplied command identity: idempotency keys for `send`, keyed `schedule` (**implemented** 2026-12-05, `specs/021-sender-command-identity`, no schema change) | SF-9, SF-15 | G-ADOPT-06, G-ADOPT-09 | W14, the stale-safe `dueAt` convention of W16 | P1 |
| 022 | Failure policy for outbox commands: classification by type, per-command retry budget, failure reports, Resilience4j (**implemented** 2026-12-05, `specs/022-outbox-failure-policy`, Postgres V7) | SF-14, SF-16, SF-19, SF-20 | G-ADOPT-08, G-ADOPT-10, G-ADOPT-11, G-ADOPT-12, G-ADOPT-13, G-020-10 | the rejection-translating handlers, the Stripe-sized global budget | P1 |
| 0.6.1 | Patch: model collection tolerates unresolvable library beans; set-aside no longer turns root health `DOWN` (2026-12-02; **implemented** 2026-12-03, branch `fix/0.6.1-collector-and-health`); ahead of 021 | SF-21, SF-22 | G-ADOPT-14, G-ADOPT-15 | the springdoc pin's urgency; the `deploy` health group | P1 |
| 023 | Message operations: list, redeliver and discard set-aside messages, audited (2026-12-02; **implemented** 2026-12-06, `specs/023-message-operations`, Postgres V8) | SF-23 | G-ADOPT-16 | the SQL redelivery runbook (W17) | P2 |
| 015b | Retry a failed saga from its failed step (moved after 022, 2026-11-27; after 023, 2026-12-02) | SF-5 | G-015-01 | — (booking-service does not need it) | P2 |
| later | Extra associations | SF-13 | G-ADOPT-07 | — | P3 |
| later | Testing follow-ups from 020: outbox decorator hook in test mode, `@SpringBootTest` run in the repository, Modulith `Scenario`, one shared in-memory testkit | — | G-020-04, G-020-06 (with G-008-04), G-020-08 (with G-008-01), G-020-03 (with G-009-02) | — | P3 |

Dependencies: 012 runs its reaction through 011's one `UnitOfWork` and reuses its compensation-start work. 015's
operator actions are new works on that unit of work and read the lifecycle history it writes. 017 reuses
the message store's leasing that 013 changes, so it comes after 013. 014 and 016 are independent of the rest.

---

## Feature briefs

Each brief gives the problem in generic terms, the scope, what is out of scope, the constitution points it touches, the
questions the spec must settle, and acceptance.

### 011: Saga outcome events

**Implemented and tested** (2026-11-20, container suites included; PR #18): `specs/011-saga-outcome-events/`. In short:
- one `UnitOfWork` replaces the runtime's phase-specific unit-of-work and write classes (behaviour-preserving, first).
  Every runtime write goes through it (ArchUnit, `UnitOfWorkBoundaryTest`). A work's admission is a typed sealed
  `Admission<R>` (`Proceed`, or `Skip` with a typed reason), checked against the locked instance before anything runs;
- `REQUIRES_INTERVENTION` is renamed to `COMPENSATION_FAILED`;
- `SagaCompleted`, `SagaFailed` (a step or a compensation failed) and `SagaCompensated` are committed with the terminal
  write and delivered through the outbox.

Out of 011: failure-text cleaning (G-ADOPT-03), saga steps consuming outcome events (G-011-01), and any "requires
intervention" signal, since that is an observer's judgement.

### 012: Outbox command failure feedback

**Done** (2026-11-24, `specs/012-outbox-command-failure-feedback`). The spec settled the open questions: the relay's
backoff (not `@RetryPolicy`) retries; the relay hands a value (`CommandFailure`) to the runtime's
`CommandReceiver.receiveFailure` rather than writing a `CommandFailed` event; the outcome event's trigger kind is
`COMMAND_FAILED`; a `@StartCompensation` step on the failure stays out of scope (G-012-03). The brief below is the
original proposal.

**Problem.** In-process chaining keeps a multi-step saga in one unit of work, so a rejection rolls everything back and
compensation never runs. `@Command(delivery = OUTBOX)` gives a separate transaction, but a failing handler goes to the
relay's retry and set-aside path (`Relay`: retried up to `maxAttempts`, `FinalFailure` not recognised) and the saga
never learns it. A saga cannot both commit a step on its own and learn that the step's follow-up failed.

**Scope.**
- The relay recognises `FailureClassification` for outbox commands: `FinalFailure` is not retried. Exhausting
  `maxAttempts` counts as `EXHAUSTED`.
- When an outbox command sent from a saga step fails `FINAL` or `EXHAUSTED`, a framework event
  `CommandFailed(commandId, commandType, classification, causeType, attempts)` reaches the sending instance, routed
  through `CommandId.sagaId` (one instance, not by association; the in-memory transport can key it `saga:<sagaId>` like
  outcome events, so it stays in per-instance order).
- The reaction runs in the runtime's one `UnitOfWork` (011), not in the relay's set-aside transaction: the relay hands
  the failure to the runtime, which handles it in `UnitOfWork.forInstance(sagaId)`, reusing the compensation-start work.
  That keeps one write path, and the Kafka transport later needs only to deliver the failure, not to write saga state.
- Default reaction: the instance compensates every committed step (006 order), with the failure as the
  `CompensationTrigger`, and ends with one outcome event (`SagaCompensated`, or `SagaFailed` in the compensation
  phase). Optional: a `@StartCompensation @SagaStep` that takes `CommandFailed` handles it instead, to record a named
  business outcome (see the G-011-01 question).
- A failure of an outbox command sent outside a saga keeps today's set-aside behaviour.

**Out of scope.** A step-level commit boundary (SF-2a). A success notification: success already arrives as the events
the handler records.

**Constitution.** Principle II: compensation stays step-targeted (`forStep`). Principle III: new property "a final
outbox-command failure of a saga's command leads to compensation or a `@StartCompensation` step, exactly once".

**Spec questions.**
- Does a `TransientFailure` keep using the relay's backoff (bounded by `maxAttempts`) or the step's `@RetryPolicy`? The
  sender's policy is the cleaner rule.
- What happens when `CommandFailed` reaches an instance that already ended? 011's compensation-start work already
  skips a missing or terminal instance with a diagnostic (`Skip(MISSING_OR_TERMINAL)`), which is the likely answer.
  `COMPENSATION_FAILED` (formerly `REQUIRES_INTERVENTION`) does not fit: no compensation failed.
- Ties to 011: does the relay write `CommandFailed` itself (transport-level, the Kafka transport repeats it), or hand
  the failure to the runtime's `UnitOfWork` (one write path; the brief's default)? Outcome events go through the
  terminal write's batch and are routed to no saga; `CommandFailed` is routed to exactly one instance.
- Which `OutcomeTrigger` does the ending outcome event carry: a new trigger kind for a failed command, or
  `FINAL_FAILURE` with the sending step's name?
- The optional `@StartCompensation` step on `CommandFailed` meets G-011-01: the scanner accepts only `@DomainEvent`
  step parameters. Either 012 introduces steps on framework events (and so answers G-011-01 once for both), or it
  drops the optional step and ships the default compensation only.

**Acceptance.**
- A three-step saga whose step-3 command (outbox) throws `FinalFailure` compensates steps 2 and 1, newest first, and
  emits exactly one `SagaCompensated`.
- A `CommandFailed` for an instance that already ended changes nothing and logs a diagnostic.
- A latency-stubbed remote call inside an outbox handler never runs in the unit of work that holds the instance's
  earlier writes.

**Docs now (D1, D2, D3, D5).** Even before 012: a final failure compensates only after a unit of work committed; the
events that continue the same instance run in the same unit of work; `CommandGateway.send` marks the transaction
rollback-only before rethrowing; an outbox command's failure is not reported to the saga yet.

### 013: Active/standby relay

**Status (2026-11-26).** Done by `specs/013-active-standby-relay`: a fenced leader lease in the message store
(`LeaderElection`, `LeaderLease`, `MessageStore.lease(LeaderLease, ...)`, Postgres `saga_message_store_leader`), one
active relay and standbys, roles in Actuator, health (`DEGRADED`) and telemetry; the Modulith interop store shares the
same leadership. Deadlines work with several instances (G-017-02 closed). Gaps G-013-01 to G-013-06 in memory.md.

**Problem.** The in-memory transport's relay assumes one consumer per message store (007 FR-021). A second replica is
detected and logged, not coordinated. Applications must pin one replica and avoid deploy overlap.

**Scope.**
- Leader election over the store: one active relay per consumer id, the rest standby. A lease row with expiry (and
  optionally a Postgres advisory lock). Standby nodes take over when the lease expires.
- Health and the Actuator endpoint show `active` or `standby`. Metrics show the role.
- Documentation of the multi-node guarantees: the engine's instance lock is the database lock (`findByIdAndLock`). The
  in-process lock only avoids local contention. Per-key order holds because one node relays.

**Out of scope.** Partitioned leasing across active nodes (scale-out delivery: Kafka transport or a later spec).

**Constitution.** Principle IV: no new transport. `MessageStore` SPI gains lease operations, implemented by Postgres and
`InMemoryMessageStore`. The `MessageStoreContract` covers them.

**Spec questions.** Lease duration and takeover time. What a node that loses its lease mid-delivery does (finish and
commit, or abort). Whether the Modulith interop store needs the same lease.

**Acceptance.** Two application instances on one database, with a burst of events on one association, never run a step
twice and never reorder. Killing the active node hands over within the lease time.

### 014: Publish once: Spring events reach sagas, saga events reach Spring

**Implemented** (2026-11-26, `specs/014-publish-once`), tested without containers; the container suites still have to
run (G-014-06).

**Rescoped** (user decision, 2026-11-26). booking-service needs deadlines, which Modulith's publication registry cannot
hold (G-017-01), so it runs with `saga-forge.transport.modulith-interop=false`: Saga Forge keeps its own message log
and Modulith keeps its registry. A common outbox with Modulith is no longer a goal of 014; the interop mode stays as it
is, neither removed nor extended. Order: 014, then 016, then 015b (the adopter's stack is Spring Modulith and
jMolecules; 015b's operator retry has a workaround in 015's compensate and mark-resolved).

**Problem.** With two logs, an event reaches sagas and module listeners only when it is published the right way:

| Published by | `@ApplicationModuleListener`s | Sagas |
|---|---|---|
| A saga step or handler (`DomainEvents.record`) | yes, in the unit of work's transaction | yes |
| Application code through Spring's `ApplicationEventPublisher` (also Spring Data `@DomainEvents` on save) | yes | no (G-008-03) |
| Application code through Saga Forge's `EventPublisher` | only in `after-delivery` mode, outside a transaction | yes |
| An event a step of its own instance consumes | yes | not by other saga types (G-ENG-24) |

Code outside sagas publishes twice and has to know which events start a saga.

**Scope.**
1. Inbound route: an event published through Spring whose type some saga has a step for is stored in Saga Forge's log
   in the publishing transaction. Events no saga handles are not stored.
2. `EventPublisher.publish` inside a Spring transaction also publishes through Spring in that transaction, like
   `ApplicationEventPublishingOutbox` (same `saga-forge.application-events.mode`).
3. Runtime: a recorded event a step of the owning instance consumes in process is also handed to the outbox for every
   other saga type with a step for it (G-ENG-24).
4. No event stored or delivered twice: events `ApplicationEventPublishingOutbox` publishes to Spring do not come back
   through route 1; decide `ApplicationEventBridge` (keep, restrict or deprecate).
5. The starter keeps Saga Forge's own log when the model declares a deadline instead of failing startup under the
   interop default (G-017-01).

**Keep options open.** Saga Forge's log stays a saga transport, not the application's integration-event bus (only
event types a saga handles are stored; whether a later Kafka transport publishes integration events is open,
G-014-02). The ordering key stays the event's `@AggregateIdentifier` on every route, so a Kafka transport can
partition on it. Route 1 is a starter adapter over `Outbox`/`MessageStore`; core gains nothing Spring-specific. The
ordering limits of two logs are recorded (G-014-01).

**Out of scope.** A common outbox with Modulith; Modulith event externalization and `Scenario` support (G-008-01);
the Kafka transport; deadlines under interop (G-017-01 accepted).

**Constitution.** Spring code stays in the starter (Principle I). The G-ENG-24 change is a runtime rule (Principle
III: fan-out property revised).

**Spec questions.** Route 1 opt-in or on by default; whether it needs an active Spring transaction or relies on the
transport's `IN_TRANSACTION` outbox joining it; how route 4's check recognises an event Saga Forge published itself;
interplay with 016 (Spring Data `@DomainEvents` reach sagas through route 1, so 016 narrows to markers and non-Spring
harvesting).

**Acceptance.** An event published by any of the three routes reaches a saga step and an `@ApplicationModuleListener`
exactly once each, durably, after commit; a recorded event that continues its own saga also starts another saga type
with a step for it.

### 015: Saga operations: query, repair, recovery

**Status: done (2026-11-26).** Queries, the three repairs, recovery sweeps, stranded-start adoption and the starter's
`sagas` endpoint ship; the retry of a failed step is 015b, next. New limitations: memory.md G-015-02 to G-015-09.

**Problem.** The engine keeps rich instance state but exposes it only through the `StorageProvider` SPI. There is no
supported way to find instances, or to get a `FAILED`, `COMPENSATION_FAILED`, stranded `CREATED` or stalled
`COMPENSATING` instance moving again.

**Scope.**
- Runtime API `SagaOperations`: `find(sagaId)`, `findByAssociation(property, value)`, `list(filter, page)` (status,
  saga type, updated before/after).
- Repair: `resumeCompensation(sagaId)` (out of `COMPENSATION_FAILED` or a stalled `COMPENSATING`),
  `compensate(sagaId, reason)` (force compensation of committed steps), `markResolved(sagaId, reason)` (operator closes
  it with no further effect), `retry(sagaId)` (see questions).
- Every action writes lifecycle history with operator, reason and time. Operator identity comes from a host SPI.
- Each action is a work on 011's one `UnitOfWork`, with an admission that skips instances in the wrong status;
  `resumeCompensation` reuses the compensation work. A repair that ends an instance emits its outcome event.
- A view record: steps with attempts, timing, classification, compensation status. Context values excluded by default.
- Recovery: an optional sweeper that resumes `COMPENSATING` instances with no new event (G-006-05) and stranded
  `CREATED` instances (G-ENG-05).
- Starter: Actuator read operations on by default, write operations opt-in. Gauges per status
  (`saga_forge.instances{status}`).
- `StorageProvider` gains a paged query by status and type (Postgres and test doubles).

**Out of scope.** A UI. Editing context values.

**Constitution.** New terminal outcome for `markResolved`: either a new status or a recorded resolution on the
terminal status. Principle III: transitions allowed for operator actions.

**Spec questions.**
- `retry` re-runs the failed step, so it needs the triggering event. Options: store the trigger with the `FAILED`
  write, redeliver it from the message store when the transport kept it, or allow retry only for instances whose
  trigger is retrievable. This decides the feature's size.
- Do "cancel" and "markResolved" differ? (Cancel compensates, resolve does not.)
- Who may call write operations over HTTP (security decision, G-008-02).

**Acceptance.** A `FAILED` instance whose cause was fixed is retried through the API and completes. A
`COMPENSATION_FAILED` instance is resumed and ends `COMPENSATED`. Each action shows in the history.

### 015b: Retry a failed saga from its failed step

**Split from 015** (user decision, 2026-11-26): 015 ships query, repair (resume compensation, compensate, mark
resolved) and recovery without retry. Moved after 021 and 022 (user, 2026-11-27): booking-service does not need it,
since its failed requests are terminal and operators compensate.

**Problem.** A `FAILED` instance (an `UNCLASSIFIED` failure, effects kept in place) whose cause an operator fixed
cannot be re-run: the failed step needs the event that triggered it, and the runtime does not keep it. The only
operator options after 015 are to compensate it or mark it resolved.

**Scope.** An operator `retry(sagaId, OperatorRequest)` on 015's operations API and Actuator write operations that
re-runs the failed step with its triggering event, in the one `UnitOfWork`, recorded in history.

**Spec questions.** Where the triggering event comes from: stored with the `FAILED` write (a durable event payload in
storage, which meets the durable value rules of 009 and the Postgres codec), redelivered from the message store when the
transport kept it (set aside or retained), or retry allowed only when one of those is available. Whether a retried
step's `@RetryPolicy` attempts restart. Whether `COMPENSATION_FAILED` has a retry distinct from 015's resume.

**Acceptance.** A `FAILED` instance whose cause was fixed is retried through the API and completes; its history shows
the retry with operator and reason.

### 016: Marker SPI and jMolecules adapter

**Status (2026-11-27).** Done by `specs/016-marker-spi-jmolecules`: the SPI is `core.spi.model.DomainTypeResolver`,
composed by `DomainTypes`; `saga-forge-jmolecules`; `AggregateEventSource` with the runtime's harvest before the save.
Narrowed after 014: the starter ships no Spring Data event source (Spring Data `@DomainEvents` reach sagas through 014's
inbound route), and the jMolecules module ships none (jMolecules has no convention, G-016-03). Gaps G-016-01 to G-016-09.

**Problem.** The model accepts only Saga Forge's own markers. A project that keeps framework types out of its domain
must double-annotate aggregates or translate events in the application layer. Recording needs the static
`DomainEvents.record`, which a pure domain cannot call.

**Scope.**
- Core SPI `ModelVocabulary` (name to settle): tells the scanner which types and members count as aggregate, aggregate
  identifier and domain event, and how an event maps to its aggregate. The default is today's annotations.
- New module `saga-forge-jmolecules`: `@AggregateRoot`/`@Identity`/jMolecules `@DomainEvent` and the type interfaces.
  An event's aggregate is resolved from its identity type, or an explicit mapping when ambiguous.
- Core SPI `AggregateEventSource`: after a handler's aggregate is saved, the engine collects events the aggregate
  holds and records them as if `DomainEvents.record` had been called. The starter supports Spring Data's
  `@DomainEvents`/`@AfterDomainEventPublication`, and the jMolecules module supports its conventions.
- The scanner's error texts name the marker actually used.

**Out of scope.** Fluent model registration. Handlers returning events.

**Constitution.** Principle I: jMolecules only in its own module. Principle II: markers stay annotations. Principle
III: Properties 16 and 17 are restated over "aggregate marker" and "identifier marker". The architecture.md section
"jMolecules consideration" becomes this design (and fixes G-002-04).

**Acceptance.** A sample whose domain package depends only on jMolecules (ArchUnit check) runs the canonical saga end to
end, events harvested from aggregates.

### 017: Durable scheduling: deadlines, scheduled commands, durable backoff

**Status (2026-11-25).** Deadlines and scheduled commands are implemented by `specs/017-saga-deadlines`, ahead of 013 by
decision; 013 then made them work under its leader lease (G-017-02, closed 2026-11-26). Durable `@RetryPolicy` backoff was left out and stays open (G-005-01, G-005-02). Gaps
G-017-01 to G-017-10 in memory.md.

**Problem.** Nothing in Saga Forge can wait in time. A saga waits for its next event forever (G-ENG-25). Retry backoff
blocks the calling thread and is capped at 30 s (G-005-01, G-005-02). Every deadline lives in application tables and
schedulers.

**Scope.**
- Message store: messages with a due time, not delivered before it, cancellable by id. Appended in the unit of work's
  transaction.
- `CommandGateway.schedule(command, Instant)` → `ScheduledCommandId`, plus `cancel(id)`.
- Saga deadlines, annotation-driven: a step declares that a deadline starts (named, with a duration from a property or
  the context). A `@SagaStep` takes a framework `DeadlineReached(name)` event. Open deadlines are cancelled when the
  instance ends.
- `@RetryPolicy` can wait durably beyond the in-process cap: the attempt is rescheduled instead of sleeping.

**Out of scope.** Cron-style recurring schedules.

**Spec questions.** Clock source and precision. Behaviour for overdue messages after downtime. Whether deadline
durations may come from `SagaContext`.

**Acceptance.** A saga whose deadline expires runs its timeout step once, after a restart in between. A deadline set
before completion never fires after it. A retry waiting 10 minutes holds no thread.

**Example to add with this spec.** Extend the checkout story in `saga-forge-example`
(`io.github.gkosharovdev.sagaforge.example.checkout`, `docs/use-cases.md` §1, README) with
saga-owned deadlines: a payment window in `CheckoutSaga` (the customer abandons a card challenge) and a
courier-assignment deadline in `FulfilmentSaga`, each ending in a `@StartCompensation` timeout step, with fixture
tests that advance `FixtureClock`. The example was written without deadlines on 2026-11-24 for this reason.

**Input from the checkout story (2026-11-24)**, for the spec:
1. One `DeadlineReached` event type allows one deadline step per saga (Property 11 allows one step per event type), and
   the scanner rejects a step whose parameter is not a `@DomainEvent` (as in G-011-01). Checkout already needs two
   deadlines: the step needs a name filter, or each deadline its own event type.
2. Cancelling only when the instance ends is too late: "a courier within two hours" must stop once `CourierAssigned`
   arrives, while the saga keeps waiting days for delivery. A deadline needs cancelling when the awaited step
   completes (declared on the deadline, or by a later step).
3. Durations from `SagaContext` are needed, not only from properties: the payment window and courier SLA vary per
   order (express or standard).
4. A deadline due while the instance is `COMPENSATING` must not start a second compensation; "never fires after
   completion" should cover every non-`RUNNING` status.

### 018: Versioned schema migrations

**Problem.** The Postgres module ships `schema.sql` plus `schema-upgrade-0NN.sql` for the host to apply. Flyway users
copy them under their own numbers and guard against drift.

**Scope.**
- Flyway-compatible resources under their own location, for example `db/migration/saga-forge/postgres`, applied with a
  separate history table so numbering never clashes with the application's.
- The starter runs them when Flyway is on the class path (`saga-forge.storage.postgres.initialize-schema=migrate`).
- A `validate` mode checks tables, columns and constraints at startup and fails with a clear difference.

**Out of scope.** Liquibase (on request). MySQL and MongoDB.

**Acceptance.** An application with its own Flyway migrations at V1..V62 starts with Saga Forge migrations applied and
both histories intact. A missing column fails `validate` with its name.

### 019: Process metadata propagation

**Problem.** An instance records no correlation data, and handlers do not see the context of the request or message
that triggered them. Only OpenTelemetry trace context travels (010).

**Scope.**
- Core SPI `MetadataProvider` captures a string map when an instance starts and when a message is sent. Stored on the
  instance and in history, and carried on messages next to `traceContext`.
- Handlers, steps and compensations can read it (an injected `SagaMetadata`, or a parameter).
- Starter: capture from and restore to SLF4J's MDC for configured keys (`saga-forge.metadata.mdc-keys`).
- Included in 015's view. Adding it to outcome events changes 011's contract, which carries no context value or saga
  field on them, so the spec must decide it explicitly.

**Out of scope.** Typed metadata, fixed fields such as "initiator".

**Constitution.** Principle I: MDC only in the starter. `MessageStore` and Postgres schema gain a metadata column.

**Acceptance.** A correlation id set in the MDC of an HTTP request appears in the MDC of every step, handler and
compensation of the saga it starts, across transport hops and a restart.

**Status (2026-11-27).** Done by `specs/019-process-metadata`. The SPI is `MetadataAccessor` (`capture`/`restore` with
a `Scope`), not `MetadataProvider`, since it must also put metadata back. The instance keeps its start metadata; each
history entry the delivery's; every stored message the unit of work's. Outcome events carry none (D6). Saga code reads
it through a `SagaMetadata` field or handler parameter (D7, rules R32/R33, Property 50). Postgres V6 adds the columns.
The acceptance is `saga-forge-example-spring`'s `MetadataContainerTest`; its example has no outbox command
(G-019-08).

### 020: Spring context tests without a database

**Done 2026-11-30** (`specs/020-spring-context-tests`): `saga-forge-spring-boot-test`, test scope only (DEC-020-01);
G-009-01 closed; gaps G-020-01 to G-020-12.

**Problem.** Postgres is the only storage, so a Spring context test without Testcontainers must switch Saga Forge off,
and wiring mistakes show only in container suites. `SagaFixture` tests sagas, not wiring.

**Scope.**
- `saga-forge-test` gains Spring support: `@AutoConfigureSagaForgeTest` (or a test property) replaces storage and
  transport with the fixture's in-memory plug-ins and runs the real engine with synchronous delivery.
- Reuses 009's in-memory plug-ins, which also addresses G-009-02 (duplicated doubles).

**Out of scope.** Any in-memory storage usable in production.

**Amended 2026-11-30** (from booking-service's 0.5.0 assessment, SF-19/SF-20): the test mode reproduces rollback-only
after a failing joined unit of work and verifies it under Postgres (G-ADOPT-13), takes outbox command attempts from
`saga-forge.transport.max-attempts`, shows set-aside commands sent outside a saga to the test, documents and tests
asynchronous listeners (G-020-08), and proves advice on proxied handler beans runs (G-ADOPT-11). See
`specs/020-spring-context-tests/spec.md` "Amendments 2026-11-30".

**Decision needed.** In-memory storage is a storage kind outside Principle IV's list. It is acceptable only as
test-scope code in `saga-forge-test`. This needs the user's explicit yes before specifying.

**Acceptance.** A Spring context test for the Spring example, with no database, sends a request and sees the saga
complete.

### 021: Sender-supplied command identity

**Status: implemented** 2026-12-05 (`specs/021-sender-command-identity`). Keyed `send`/`schedule`, `reschedule`, cancel by
`ScheduledCommandId.of(type, key)`; the store's primary key does the deduplication, so no V7 migration was needed.
Remaining limits: G-021-01 to G-021-06 in memory.md.

**Problem.** Inside a saga, command identity is solid: a step's command gets a deterministic `CommandId`, and a relayed
outbox command is marked consumed inside its handler's transaction. Outside a saga it is not: `send` takes a random
`CommandId.unscoped`, and `schedule` a message id built from the random unit-of-work id. Code that sends from an
at-least-once listener (a policy) appends a second message on every redelivery, and the store cannot tell. Saga Forge
never sees a Spring Modulith listener's publication id, so the identity has to come from the sender. Today adopters
carry a business key in every command, keep two idempotency paths in handlers, and make every scheduled command carry
its due time so a stale one is ignored, which still lets two commands for the same due time both run (G-ADOPT-06,
G-ADOPT-09).

**Scope.**
- `CommandId.derived(commandType, key...)`: a name-based identity from the sender's idempotency key.
- `CommandGateway.send(command, key)` and `schedule(command, at, key)`: the stored message's id and the handler's
  `CommandId` come from the key, so a handler has one idempotency path whoever sent the command.
- Schedule-if-absent: scheduling a key whose message is still pending changes nothing and returns the existing
  `ScheduledCommandId`. `reschedule(key, at)` moves the due time; `cancel(key)`.
- `MessageStore` and Postgres: unique message ids on append, a lookup by key; the in-memory store and the fixture
  follow.
- Inside a saga step, the saga-scoped identity stays the default.

**Out of scope.** Deduplicating events. Business deduplication of user intent (kept out of Saga Forge).

**Constitution.** Principle III: a new property "a command sent or scheduled twice with the same key is stored and
handled at most once while its message is retained". Principle II: the key is a call argument, not an annotation, because
the same command type can be sent by several senders with different keys.

**Spec questions.** How long a consumed key is refused (the retention window is the likely answer). Whether `send` with
a key of an already consumed message is silently dropped or reported. Whether the key is scoped by command type.
Whether `reschedule` of an already delivered message is an error or a no-op.

**Acceptance.** A policy redelivered three times sends one command and schedules one; a rescheduled deadline command
runs once, at its new time; a handler sees the same `CommandId` on each redelivery. The same holds in a Spring context
test (020's test mode takes its store from the fixture, so it follows): a redelivered listener sends one command. A
key-derived `CommandId` also survives `SagaFixture.reset()` unchanged, which removes G-020-09 for keyed sends (saga-scoped
ids still restart).

### 022: Failure policy for outbox commands

**Status: implemented** 2026-12-05 (`specs/022-outbox-failure-policy`). `FailureClassifier`/`FailureClassifiers` before the
markers, `saga-forge.failures.*`, `@Command(retry = ...)` (R34) and per-type budgets, `FailureCauses` on failures and
triggers (V7), `CommandFailed` for non-saga commands, the Resilience4j adapter and recipe, the JDK-proxy startup check,
the outbox post-processor keeping the dispatcher role. Remaining limits: G-022-01 to G-022-08 in memory.md.

**Problem.** Classification works only through the marker interfaces `TransientFailure`/`FinalFailure`, which a
jMolecules-only domain cannot implement, so an unmarked business rejection in an outbox handler is retried for minutes
before the sender compensates; adopters wrap every domain rejection in an application exception (G-ADOPT-08). The relay's
retry budget is global, sized either for a remote provider or for local commands (G-ADOPT-10). Applications that use
Resilience4j meet multiplied retries, two places deciding retryability and an untested question of whether its advice
even runs on a handler (G-ADOPT-11). A failure report names only the outermost exception's type, so a wrapper hides the
domain type (G-ADOPT-12). A non-saga outbox command that fails for good is set aside and reported to no one
(G-ADOPT-13).

**Scope.**
- Core SPI `FailureClassifier`, consulted before the marker walk, composed like `DomainTypes`; the starter exposes a
  property listing exception types as final or transient and collects `FailureClassifier` beans.
- A per-command retry budget for outbox commands: `@RetryPolicy` on `@Command(delivery = OUTBOX)` (framework-owned,
  never an alias of a third-party annotation) or a per-type property; the global settings stay the default.
- Starter adapter, when Resilience4j is on the class path: `CallNotPermittedException` and `BulkheadFullException`
  are transient. `ignoreExceptions` is not mapped to final.
- Guide recipe "Resilience4j inside a command handler": timeouts, breakers and bulkheads around the outside call, no
  long Resilience4j retries in handlers, total calls = Resilience4j attempts times relay attempts. State what step
  `@RetryPolicy` does that Resilience4j cannot: roll back and re-run the whole unit of work.
- A test that Resilience4j advice runs on a `@CommandHandler` bean invoked by the runtime.
- `CommandFailure`, `CompensationTrigger` and `OutcomeTrigger` gain the cause chain's types (outermost first) or the
  classifying type, beside `causeType` (G-ADOPT-12).
- A non-saga outbox command that fails for good is reported to the application as a framework event (for example
  `CommandFailed`), delivered through the outbox like 011's outcome events, routed to no saga, carrying the command
  type, classification, cause types and 021's sender key (G-ADOPT-13). Depends on 021 for the key. The fixture and
  the Spring test mode gain an expectation for that event, beside 020's `expectCommandSetAside`.
- The Resilience4j advice test covers the proxy kinds 020 found (G-ADOPT-11): CGLIB proxies run their advice, while a
  JDK interface proxy of a handler bean is accepted at startup and fails at the first handling with
  `BeanNotOfRequiredTypeException`. Either the runtime resolves handler beans so that a JDK proxy works, or startup
  rejects it with a clear message.
- The starter's outbox post-processor keeps a bean's other roles: an `Outbox` that is also the `EventDispatcher` stays
  the dispatcher after `ApplicationEventPublishingOutbox` wraps it, or startup names the two-bean rule (G-020-10).
- Added 2026-12-02 (SF-24, G-ADOPT-17): the Resilience4j recipe also says what an outbox handler's transaction holds
  during a remote call, and a container test settles whether a lazily connecting `DataSource`
  (`LazyConnectionDataSourceProxy`) keeps the connection out of a service handler's call until its first statement. If it
  does, the recipe recommends it; if not, the recipe says so and G-ADOPT-17 stays open for an API.

**Out of scope.** Failure categories with business meaning (rejected in the first verdict table). Durable step retry
backoff (G-005-01, G-005-02), which may reuse 021's keyed scheduling later.

**Constitution.** Principle I: Resilience4j only in the starter. Principle III: R19/Property 29 revised for a
classifier and for retry on commands.

**Spec questions.** Order between classifier, markers and `@RetryPolicy.retryOn` when they disagree. Whether a step's
`@RetryPolicy` also consults the classifier (it should: one classification). Whether the per-command budget can be
overridden by property.

**Acceptance.** A domain exception named final by configuration compensates the sender on the first failure, with no
Saga Forge type in the domain; a remote command retries for minutes while a local one gives up at once; an open
Resilience4j breaker leads to the relay's backoff, not to compensation; a compensation can tell a wrapped domain
rejection by the domain type; a policy's rejected outbox command produces one failure event the policy's module can
listen for.

### Triage of the 060 findings (2026-12-02)

booking-service migrated all its sagas to 0.6.0 (spec 060, PR gkosharovdev/booking-service#74) and filed four findings.
Each was checked against master on 2026-12-02; all four hold, and the code agrees with the issues except where noted.

**SF-21 (#34), bug, patch 0.6.1.** `SagaModelCollector.collect()` loops over `getBeanDefinitionNames()` and calls
`isModelClass(type)`, which calls `type.getDeclaredMethods()` with no guard. The package scan already treats an
unloadable class as "not a candidate" (`DomainTypeFilter`, G-016-01); the bean loop is the only unguarded path. Fix:
catch `LinkageError` and `TypeNotPresentException` around `isModelClass` in the bean loop; outside the scanned packages
skip the bean with a DEBUG `System.Logger` entry naming bean and type; inside them throw
`SagaForgeConfigurationException` naming the class, like `scan`. Out: restricting the loop to the scan packages
(breaks hosts whose handler beans come from `@Import` or another package), a property to switch the loop off. Test: an
`ApplicationContextRunner` bean whose method names a class removed from a child class loader.

**SF-22 (#35), bug in a default, patch 0.6.1, P1.** `SagaForgeHealthIndicator.doHealthCheck` calls `builder.down()`
when `counts().get(SET_ASIDE) > 0`. *Default decision:* set-aside stays out of the root status by default. Reasons: a
set-aside message is a business event that a restart or a deploy cannot fix, so it must not fail liveness, readiness
or deploy gates; Spring Boot 4 offers no way to drop one contributor from the root group (only disabling it, which
loses the detail, or a separate group, which every host would have to invent); the starter already has the
precedent of `DEGRADED`, a custom status that stays out of the root unless the host lists it in
`management.endpoint.health.status.order` (verified: `SimpleStatusAggregator` filters statuses not in the order, Boot
4.1.3). So: report a custom status (proposed `ATTENTION`, "messages wait for an operator") with the `setAside`
detail; `DEGRADED` wins over it when both hold, since nothing is delivered then. A host that relied on `DOWN` adds
`attention` to the status order before `up` and maps it to 503: two Boot properties, documented in the starter README
and the guide. This is a behaviour change in a patch, acceptable before 1.0 and announced under "Changed"; the gauge
stays the alerting signal. Out: a new Saga Forge property, the `readiness` group.

**SF-23 (#36), missing feature, 023, P2.** Confirmed: `SagaForgeEndpoint` has one `@ReadOperation`;
`MessageStoreQueries.redeliver` and `find` exist only in Java; nothing records who redelivered. The issue proposes a
`saga-forge.actuator.write-operations` property; the code's established pattern (015's `SagasEndpoint`) is Boot's
`management.endpoint.<id>.access` plus an authenticated principal, so 023 follows that. Overlaps: 015/015b's operator
surface (same access rules, `OperatorRequest`, 409 answers); 015b may reuse redelivery as one source of a failed
step's trigger event; 022's failure event for non-saga commands (SF-20) tells an application a message was set aside,
023 lets an operator act on it. Brief below.

**SF-24 (#37), documentation gap plus a deferred feature.** Confirmed: `CommandReceiver.receive` opens a unit of work,
runs the handler, calls `OutboxCommand.inTransaction` (the consumed mark) in the same transaction and commits;
`@CommandHandler` has no attributes. The issue says the guide advises remote calls outside any transaction "for saga
steps"; the guide does not say that. Recipe 4 offers an outbox command for "a slow card charge" without saying the
handler still runs in a transaction, which is the actual documentation gap. The cost is bounded: one pooled connection
idle in transaction per busy relay worker (`saga-forge.transport.workers`, default 4); no saga instance lock is held.
The three options:

| | Relay retries | `COMMAND_FAILED` to the sending saga | Idempotency through `CommandId` |
|---|---|---|---|
| Two-phase handler (`prepare` outside, `record` inside) | unchanged: either phase throwing fails the delivery, backoff and set-aside as today | unchanged: the relay classifies whichever phase threw | the remote call is outside the consumed mark, so a crash between `prepare` and the commit repeats it: the provider key must be `commandId.value()`, as today. Local writes stay exactly once. Costs a new handler shape (Properties 14/15, scanner rules, a value handed from phase to phase), and aggregate handlers cannot use it (the aggregate is loaded in the transaction) |
| `@CommandHandler(transaction = NONE)` | unchanged for exceptions | unchanged | the consumed mark needs a transaction of its own after the handler returns, so the handler's own short transactions and the mark are no longer atomic: local effects become at-least-once too, and `DomainEvents.record` has no unit of work. Breaks the guarantee 007 built ("a relayed command is marked consumed in its handler's transaction") |
| Document the pattern only | unchanged | unchanged | unchanged: the provider key is `commandId.value()` (or the business key until 021) |

Decision: document now (recipe 4, G-ADOPT-17), probe the lazy-connection pattern in 022's recipe test, defer the two-phase
handler until an adopter shows connection pressure, reject `transaction = NONE`. Relation to SF-17 (one poll per outbox
hop): splitting a remote call into its own command adds a hop, so the usual workaround costs latency; the two-phase
handler would not.

### 023: Message operations

**Problem.** The in-memory transport sets a message aside after `max-attempts`, a `FinalFailure` or an unreadable
payload, and only Java code can see or move it (`MessageStoreQueries.find`, `redeliver`). The starter's `sagaforge`
endpoint shows counts only. Operators who fixed a cause run SQL against `saga_message_store`, which depends on internal
columns, skips the relay signal and records no operator. A message that must never run has no supported way out
(G-ADOPT-16).

**Scope.**
- Transport API: `MessageStoreQueries` gains a paged listing of set-aside messages (id, payload type, ordering key,
  reason, attempts, set-aside time, saga id when saga-scoped), `redeliver(messageId, OperatorRequest)` and
  `discard(messageId, OperatorRequest)` (`CANCELLED` with the reason), each answering applied or not applied with a
  reason (as 015's `RepairResult`).
- Audit: the operator, reason and time are recorded with the message, readable through the listing, and logged
  (`saga.transport.message.redelivered`, `saga.transport.message.discarded`). Where they are stored (columns, or the
  message's `metadata`) is a spec question; a new column means a Postgres migration (V7).
- Starter: read operations on the `sagaforge` endpoint (or a `messages` endpoint); write operations off by default,
  enabled with `management.endpoint.<id>.access=unrestricted`, an authenticated principal required, as `sagas` does.
- Fixture and Spring test mode: an expectation for a discarded message beside `expectCommandSetAside`.
- Telemetry: counter `saga_forge.message.operations{action}`.

**Out of scope.** Bulk redelivery over a query (as G-015-05); editing a payload; operations on consumed messages;
Modulith interop's registry (its own tools apply).

**Constitution.** Principle I: Actuator stays in the starter; core gains no Spring type. Principle IV: no new storage
or transport. `MessageStore` gains an operator-aware discard, covered by `MessageStoreContract`.

**Spec questions.** Whether discarding a saga-scoped command whose saga was not yet told reports it (`receiveFailure`)
or refuses it. Whether redelivery resets the attempt count. Whether discard reuses 017's `MessageStore.cancel` (today
for pending scheduled messages). One endpoint or two.

**Acceptance.** A command set aside because its handler threw is listed over Actuator, redelivered after the fix, runs
once, and the listing shows the operator; a discarded message never runs and shows as `CANCELLED` with the reason;
without a principal or with read-only access, the write answers 401/403.

### Later (P3)

- **Two-phase outbox command handler (SF-24, G-ADOPT-17).** A remote call outside the handler's transaction, the result
  recorded inside. Only if 022's lazy-connection probe fails and an adopter shows connection pressure.
- **Extra associations (SF-13).** `SagaLifecycle.associateWith(property, value)` from a step, stored in
  `saga_association` (the schema already allows several rows). Routing and the duplicate-start check must consider
  every association.
- **Testing follow-ups from 020.** Each waits for an adopter to ask:
  - An outbox decorator hook in test mode, so an application can wrap the outbox without defining its own `Outbox`
    bean, which test mode refuses (G-020-04).
  - Running the `@SpringBootTest` path in this repository with `SpringExtension`, instead of the hand-driven
    `TestContextManager` (G-020-06, with G-008-04).
  - Spring Modulith `Scenario` support for awaiting asynchronous listeners, beside the `SyncTaskExecutor` recipe
    (G-020-08, with G-008-01).
  - One shared in-memory testkit module for the fixture's plug-ins and the runtime's test-jar doubles, once a second
    host (Quarkus, G-007-01) needs them (G-020-03, G-009-02).

---

## Kept out of Saga Forge

These stay in applications, whichever adopter asks.

- Business deduplication of user intent (request fingerprints, business idempotency keys on aggregates).
- Failure categories that name business meaning (rejection, authorization, conflict).
- Provider-specific secret patterns. The redactor SPI is where an application adds them.
- Read models and progress projections built from business events.
- Choreography policies that are business reactions (`@ApplicationModuleListener`s).
