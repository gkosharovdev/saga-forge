# Contract: Per-Command Retry Budget

Covers FR-007 to FR-010, rule R34. Research: [R4](../research.md#r4-a-per-command-retry-budget).

## Declaration

```java
@Command(delivery = CommandDelivery.OUTBOX,
         retry = @RetryPolicy(maxAttempts = 8, initialBackoffMillis = 1_000, multiplier = 2.0,
                              maxBackoffMillis = 60_000, retryOn = SocketTimeoutException.class))
public record ChargeCard(String orderId, String amount) {}
```

## R34 (scanner)

| Violation | Error names |
|---|---|
| `retry` has more than one element | the command type, "R34", "at most one" |
| `retry` with `delivery = IN_UNIT_OF_WORK` | the command type, "R34", "only outbox commands" |
| an element fails an R19 value check (`maxAttempts < 1`, negative backoff, `multiplier < 1.0` or not finite, `maxBackoffMillis` below `initialBackoffMillis` when not 0, an `Error` in `retryOn`) | the command type, "R34", the attribute |

`maxTotalRetryBackoff` is not checked for commands.

## Resolution (relay and fixture)

| Source | Wins when |
|---|---|
| `TransportSettings.commandRetry()[className]` (starter: `saga-forge.transport.commands[<class>].*`) | present; unset fields fall back to the annotation's, then the global ones |
| `@Command(retry = ...)` | present and no property |
| `TransportSettings.maxAttempts/initialBackoff/maxBackoff` | neither |

`retryOn` comes only from the annotation (G-022-05).

## Waits

Attempt `k ≥ 2` of a declared budget is due `min(initial * multiplier^(k-2), cap)` after attempt `k-1` failed; `cap`
is `maxBackoff`, or `initial` when it is 0. The global budget keeps `Backoff.after`. The wait is stored as a due time
(`MessageStore.recordFailure`); nothing sleeps.

## Starter validation

A `saga-forge.transport.commands` key that is not the class name of an outbox command in the collected model fails
startup with `SagaForgeConfigurationException` ("... is not an outbox command of the saga model"), analysed by the
existing failure analyzer.

## Fixture

A declared budget's `maxAttempts` replaces `SagaFixture.Builder.outboxCommandAttempts` for that command type; each wait
advances the `FixtureClock`.

## Tests

- Two command types, budgets 8 and 2, under continuous transient failure: 8 and 2 attempts, waits as above (SC-002).
- Property override 3 over annotation 8: 3 attempts.
- Scanner cases for each R34 row.
- Unchanged global behaviour for a command with no budget (existing relay suites).
