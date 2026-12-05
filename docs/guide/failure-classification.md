# Failure classification

When a step or an outbox command's handler throws, Saga Forge decides what the failure means before it decides what to
do:

| Classification | Meaning | A step | An outbox command |
|---|---|---|---|
| `TRANSIENT` | trying again may succeed | retried within its `@RetryPolicy` | retried within its budget |
| `FINAL` | trying again cannot help | not retried; compensates if an earlier unit of work committed | set aside at once; its saga compensates |
| `EXHAUSTED` | transient, but the retry budget is spent | as `FINAL` | as `FINAL` |
| `UNCLASSIFIED` | nothing decided | not retried; the saga ends `FAILED` | retried within its budget, then `EXHAUSTED` |

This page shows how to make that decision for exceptions you do not own, such as a domain marked only with jMolecules
or a client library's exceptions, how to give one outbox command its own retry budget, and how to react when a command
no saga sent fails for good.

## Where a classification comes from

Every failure is classified once, with one composition shared by the steps and the outbox relay, in this order:

1. An `Error` (an `OutOfMemoryError`, say) is never retried: `UNCLASSIFIED`.
2. **Failure classifiers**, first verdict wins: the exception type lists of `saga-forge.failures.*`, then your
   `FailureClassifier` beans in `@Order`, then the Resilience4j adapter when Resilience4j is on the class path.
3. The **markers**: an exception, or one of its causes, implementing `TransientFailure` or `FinalFailure`.
4. A step's `@RetryPolicy(retryOn = ...)`, or an outbox command's budget's `retryOn`: `TRANSIENT`.
5. Otherwise `UNCLASSIFIED`.

A classifier answers for the whole cause chain it is given; it may return no verdict and leave the decision to the
next one. The markers keep working: a classifier is only consulted first.

## Name exception types final or transient

The simplest classifier is a property. This one makes the mail service's address rejection final, although the
exception implements no Saga Forge type:

```properties
saga-forge.failures.final-types=io.github.gkosharovdev.sagaforge.example.spring.AddressRejectedException
```

Source: `saga-forge-example-spring/src/main/resources/application.properties`

`saga-forge.failures.transient-types` lists the transient ones. A listed type matches subclasses too, anywhere in the
cause chain; the outermost matching exception decides. One type in both properties fails startup; an exception that
matches a final and a transient type (a subclass of both) is final.

Without Spring, or in a fixture test, build the same classifier with `ExceptionTypeClassifier`:

```java
SagaFixture fixture =
    SagaFixture.of(OrderProcessingSaga.class)
        .handlers(new PaymentService(provider))
        .failureClassifier(
            ExceptionTypeClassifier.builder().finalOn(PaymentDeclinedException.class).build())
        .build();
```

Source: `saga-forge-example/src/test/java/io/github/gkosharovdev/sagaforge/example/OrderProcessingSagaFixtureTest.java`

A hand-assembled host passes it to `SagaRuntime.Builder.failureClassifier(...)` and to
`InMemoryTransport.Builder.failureClassifier(...)`; pass the same classifiers to both.

### A classifier of your own

Implement `FailureClassifier` when a rule is more than a type list, and register it as a bean. The starter's
Resilience4j adapter is one: it names Resilience4j's rejections (an open breaker, a full bulkhead) transient and
leaves every other failure to the next classifier.

```java
public Optional<FailureVerdict> classify(Throwable failure) {
  Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
  for (Throwable element = failure;
      element != null && seen.add(element);
      element = element.getCause()) {
    if (rejection(element.getClass())) {
      return Optional.of(FailureVerdict.transientBy(element.getClass()));
    }
  }
  return Optional.empty();
}
```

Source: `saga-forge-spring-boot-starter/src/main/java/io/github/gkosharovdev/sagaforge/spring/failure/Resilience4jFailureClassifier.java`

Name the exception that decided (`FailureVerdict.finalBy(type)` or `transientBy(type)`): it is recorded as the
deciding type. Turn the adapter off with `saga-forge.failures.resilience4j.enabled=false`. A `FailureClassifiers` bean
replaces the whole composition, property lists and adapter included.

## Give an outbox command its own retry budget

An outbox command uses the transport's global settings (`saga-forge.transport.max-attempts`, `initial-backoff`,
`max-backoff`) unless its type declares a budget of its own:

```java
@Command(
    delivery = CommandDelivery.OUTBOX,
    retry =
        @RetryPolicy(
            maxAttempts = 3,
            initialBackoffMillis = 1_000,
            multiplier = 2.0,
            maxBackoffMillis = 10_000,
            retryOn = MailboxUnavailableException.class))
public record SendReceiptCommand(String orderId) {}
```

Source: `saga-forge-example-spring/src/main/java/io/github/gkosharovdev/sagaforge/example/spring/commands/SendReceiptCommand.java`

The waits are `initialBackoffMillis × multiplier^(n−1)`, capped at `maxBackoffMillis` (0 caps them at the initial
backoff), between attempts of the relay; they hold no thread and no saga instance. `retry` is allowed only with
`CommandDelivery.OUTBOX`. A property overrides the attempts for one type without changing its code:

```properties
saga-forge.transport.commands[com.example.billing.ChargeCard].max-attempts=3
```

The property also takes `initial-backoff`, `multiplier` and `max-backoff`; `retryOn` comes from the annotation only. A type named in
the property that is not an outbox command in the model fails startup.

## What a failure records

A saga's compensation trigger, its outcome event's trigger and a `CommandFailed` event carry the failure's **cause
chain**: `causes().types()`, the exception types from the outermost in (at most 16), and `causes().decidingType()`,
the type that decided the classification (the listed type, the marker's exception or the `retryOn` match). The
message of an exception is never stored: it may hold personal data.

## When a command no saga sent fails for good

A command sent outside any saga, from a policy or a controller, has no saga to compensate. When the outbox gives up
on one, `FINAL` or `EXHAUSTED`, Saga Forge publishes a `CommandFailed` event: through the outbox like an outcome
event, to no saga, once per command. It carries the command's id (the keyed id when it was sent with an
`IdempotencyKey`), its type, the classification, the cause chain and the number of attempts; never the command's
payload or metadata.

In a Spring application it reaches your listeners:

```java
@EventListener
public void on(CommandFailed failure) {
  if (failure.commandType().equals(SendReceiptCommand.class.getName())) {
    failures.add(failure);
  }
}
```

Source: `saga-forge-example-spring/src/main/java/io/github/gkosharovdev/sagaforge/example/spring/UndeliverableReceipts.java`

To correlate the failure with the business case, send the command with a key and compare `failure.commandId()` with
`CommandId.keyed(SendReceiptCommand.class, IdempotencyKey.of("receipt", orderId))`. Turn the events off with
`saga-forge.command-failed-events.enabled=false` (or `SagaRuntime.Builder.commandFailedEvents(false)`); the message
is still set aside.

A command a saga sent never produces a `CommandFailed`: its saga compensates, and its `SagaCompensated` or `SagaFailed`
outcome event tells the story.

## Testing

The fixture applies classifiers and command budgets the way the relay does, advancing its clock for the budget's
waits, and collects `CommandFailed` events:

```java
Then then =
    attached
        .fixture()
        .whenInvoking(
            () -> attached.runtime().commandGateway().send(new Mailing.SendWelcome("u-1")))
        .expectCommandSetAside(Mailing.SendWelcome.class, FailureClassification.FINAL)
        .expectCommandFailed(Mailing.SendWelcome.class)
        .expectCommandFailed(Mailing.SendWelcome.class, FailureClassification.FINAL);
```

Source: `saga-forge-test/src/test/java/io/github/gkosharovdev/sagaforge/test/FixtureFailurePolicyTest.java`

`SagaFixture.Builder.failureClassifier(...)` adds a classifier, `commandFailedEvents(false)` turns the events off, and
`Then.expectNoCommandFailed()` asserts none. In a Spring context test (see [Spring context tests](spring-context-tests.md))
the application's classifiers apply and `CommandFailed` reaches its `@EventListener`s, as in
`saga-forge-example-spring`'s `CommandFailedPolicyContextTest`. Both apply a command type's declared `retry`; neither
applies the `saga-forge.transport.commands[...]` override.

For Resilience4j inside a handler, and what the handler's transaction holds during a remote call, see the recipe
[Resilience4j inside a command handler](recipes.md#7-resilience4j-inside-a-command-handler).
