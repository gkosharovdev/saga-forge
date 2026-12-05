# Contract: `CommandFailed` and Failure Reports

Covers FR-011 to FR-016, Property 53. Research: [R6](../research.md#r6-recording-the-cause-chain),
[R7](../research.md#r7-commandfailed-for-non-saga-commands).

## F1 Relay report

When the relay gives up on an outbox command (`FINAL`, `EXHAUSTED`, or an unreadable payload reported `FINAL`) and a
`CommandReceiver` is present, it calls `receiveFailure(new CommandFailure(id, classification, causeType, causes,
attempts), setAside)` for **every** command, saga-scoped or not. Without a receiver it sets aside directly (unchanged).
A throwing report counts as a failed attempt and is retried (012 C4, unchanged).

## F2 Runtime reaction

| Command | Work | In one transaction |
|---|---|---|
| saga-scoped | 012's `StartCompensation`/`RecordCompensationCommandFailure`/ignore | 012's writes + set-aside; no `CommandFailed` |
| not saga-scoped, events on | `ReportCommandFailure` (standalone `UnitOfWork`) | set-aside + `CommandFailed` appended last to the batch's `events` and `recordedEvents` |
| not saga-scoped, events off | `ReportCommandFailure` | set-aside only |

Diagnostic `saga.command.failed commandType=… commandId=… classification=… source=… decidedBy=… attempts=…`
(`WARNING`), no payload.

## F3 The event

`CommandFailed(eventId = "<commandId.value()>:FAILED", commandId, commandType, classification, causes, attempts,
failedAt)`; see [data-model.md](../data-model.md#corecommandcommandfailed-new-record-a-framework-event).

- Delivered through the outbox: Postgres log or Modulith registry; published as a Spring application event by the
  starter's `ApplicationEventPublishingOutbox` inside the unit of work.
- Delivered back to the runtime: handed to no saga, `HandlingReport` empty, no error, no `event.ignored` span.
- Ordering key: none (its own message id).
- Never produced for an outcome event or a `CommandFailed` (they are events, not commands).

## F4 Exactly once (Property 53)

For a non-saga outbox command given up on, the committed store holds exactly one `CommandFailed` with its `eventId`;
for a saga-scoped one, none. A report that fails after the set-aside's statement rolls both back; the redelivered report
produces the one event. Fault-injection test over the in-memory store and the Postgres container suite.

## F5 Cause chain on reports

`CommandFailure.causes`, `SagaFailure.causes` (hence `CompensationTrigger.failure().causes()`), `OutcomeTrigger.causes`
and `CommandFailed.causes` carry `FailureCauses` (C6 in [failure-classification.md](failure-classification.md)). A
compensation method taking `CompensationTrigger` can test `trigger.failure().causes().decidingType()` or
`.types().contains(...)` for a domain type (SC-003). Values persisted before 022 read back as
`FailureCauses.unknown(causeType)`.

## F6 Postgres V7

`failure_causes JSONB` on `saga_instance` and `saga_lifecycle_history`; JSON shape
`{"types": ["a.B", "c.D"], "truncated": false, "decidingType": "c.D"}`; `decidingType` omitted when `null`. The same
object under key `causes` inside `pending_retry.lastFailure` and `compensation_trigger.failure`.

## F7 Fixture and Spring test mode

`EventResult.commandFailures()`, `Then.expectCommandFailed(type)`, `expectCommandFailed(type, classification)`,
`expectNoCommandFailed()`. A Spring context test (020) sees the event through an application listener and through the
attached fixture's expectations.
