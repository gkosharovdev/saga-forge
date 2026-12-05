# Contract: Failure Classification

Covers FR-001 to FR-006, FR-010, Property 52. Types: [data-model.md](../data-model.md#core-saga-forge-core-zero-dependencies).

## C1 Order

`FailureClassifiers.classify(failure, retryOn)`:

| # | Condition | Result (`classification`, `source`, `decidingType`) |
|---|---|---|
| 1 | `failure instanceof Error` | `UNCLASSIFIED`, `NONE`, none; classifiers not called |
| 2 | first classifier, in order, returning a verdict | the verdict, `CLASSIFIER`, the verdict's type |
| 3 | `FailureClassification.of(failure)` is `FINAL`/`TRANSIENT` | it, `MARKER`, the first marked element's class |
| 4 | an element of the cause chain is an instance of a `retryOn` type | `TRANSIENT`, `RETRY_ON`, that element's class |
| 5 | otherwise | `UNCLASSIFIED`, `NONE`, none |

`causes` is always `FailureCauses.of(failure, decidingType)`.

## C2 Faulty classifiers

A classifier throwing `RuntimeException` counts as "no verdict"; the call continues with the next one and logs
`saga.failure.classifier.failed classifier=<class>` at `WARNING` with the exception. An `Error` thrown by a classifier
propagates.

## C3 Parity

For every `failure` and `retryOn`, `FailureClassifiers.none().classify(failure, retryOn).classification()` equals the
0.6.x result (markers, then `retryOn`). Property-based test over generated chains (jqwik), including cycles.

## C4 Callers

| Caller | `retryOn` | What `UNCLASSIFIED` leads to |
|---|---|---|
| `AttemptLoop` (step) | the step's `@RetryPolicy.retryOn` | no retry; `FAILED` (unchanged) |
| `RecordCompensationFailure` | none | `COMPENSATION_FAILED` (unchanged) |
| `Relay.commandFailed` | the command budget's `retryOn` | retried within the budget (unchanged) |
| `LoopBackTransport` (fixture) | as the relay | as the relay |

## C5 `ExceptionTypeClassifier`

- `finalOn(A)`, failure `W(cause = A')` with `A' extends A`: `FINAL`, deciding `A'`'s class.
- `finalOn(A).transientOn(B)`, failure `B(cause = A)`: `TRANSIENT` (outermost match wins), deciding `B`.
- One element instance of both a final and a transient listed type: `FINAL`.
- `finalOn(Error.class)`, `finalOn(X).transientOn(X)`, `finalOn((Class) null)`: `IllegalArgumentException`.

## C6 `FailureCauses`

- At most 16 types; the 17th element or a repeated element sets `truncated` and stops.
- `decidingType`, when set, is contained in `types` (it is a chain element's class).
- `unknown(t)` = `([t], false, null)`.
