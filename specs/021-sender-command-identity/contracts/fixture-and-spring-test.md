# Contract: keyed commands in the saga test fixture and the Spring test mode (021)

No new public fixture API. Keyed sends go through the application's `CommandGateway`, which in a fixture test and in
the Spring test mode (020) is the shipped runtime's gateway over `saga-forge-test`'s in-memory plug-ins.

## `SagaFixture` (record-and-answer and `handlers(...)` modes)

| # | Given / when | Then |
|---|---|---|
| F1 | `whenInvoking(() -> gateway.send(new OpenInquiry(42), IdempotencyKey.of("request-42")))` three times, `OpenInquiry` an outbox command | one `RecordedCommand` of `OpenInquiry`; with a real handler it runs once; its `commandId().value()` equals `CommandId.keyed(OpenInquiry.class, key).value()` |
| F2 | the same with an `IN_UNIT_OF_WORK` command type, three separate invocations | three handlings, each with the same `CommandId` value (D5: the handler deduplicates) |
| F3 | `schedule(reminder, at, key)` three times, then `whenTimeReaches(at)` | one handling at `at`; each call returned the same `ScheduledCommandId` |
| F4 | `schedule(reminder, t1, key)`, `reschedule(ScheduledCommandId.of(type, key), t2)`, time reaches `t1` then `t2` | not handled at `t1`; handled once at `t2`; `reschedule` returned `true` |
| F5 | `cancel(ScheduledCommandId.of(type, key))` on a pending one, then `schedule` again with the key | cancel returned `true`; the first never handled; the second `schedule` stores it again and it is handled once (SF-26, 2026-12-06) |
| F6 | `reset()`, then the same keyed send | stored and handled again (the fixture's store was cleared); same `CommandId` value as before the reset |
| F7 | a saga step sends a keyed outbox command whose handler throws a `FinalFailure` (with `outboxCommandAttempts(1)`) | the saga compensates as for an unkeyed command (012); the trigger names the command type |

The fixture keeps a key used until `reset()`; it has no retention sweep.

## Spring test mode (`@AutoConfigureSagaForgeTest`)

| # | Given / when | Then |
|---|---|---|
| S1 | an `@ApplicationModuleListener`-style policy bean sends a keyed outbox command and throws; the test publishes its event, then publishes it twice more | one command stored and handled; the listener's second and third runs commit their own work |
| S2 | the policy schedules a keyed command each time | one scheduled; `SagaFixture` clock advanced past the due time runs it once |

Both live in `saga-forge-example-spring`'s `OrderApplicationContextTest` style: no database, no container.
