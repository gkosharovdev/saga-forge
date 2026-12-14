# Testing with `SagaFixture`

`saga-forge-test` (test scope) runs a saga's given/when/then tests on the shipped `SagaRuntime` over in-memory parts:
routing by association, the unit of work, duplicates, retries and compensation behave as in production. No database,
transport or Spring context, no JUnit extension: a failed expectation throws `SagaExpectationError` (an
`AssertionError`). Public API: package `io.github.gkosharovdev.sagaforge.test`.

```xml
<dependency>
    <groupId>io.github.gkosharovdev</groupId>
    <artifactId>saga-forge-test</artifactId>
    <version>0.10.0</version>
    <scope>test</scope>
</dependency>
```

## Record and answer (the saga's own logic)

By default no command handler runs. Each command a step sends is recorded and counts as handled; the test answers it by
publishing the event the handler would have recorded.

```java
class OrderProcessingSagaFixtureTest {

    private static final BigDecimal AMOUNT = new BigDecimal("10.00");

    @Test
    @DisplayName("happy path: the payment reserves the stock")
    void paymentReservesStock() {
        SagaFixture.of(OrderProcessingSaga.class).build()
                .given(new OrderCreatedEvent("o-1", AMOUNT))
                .when(new PaymentProcessedEvent("payment-1", "o-1", AMOUNT))
                .expectCommands(new ReserveStockCommand("o-1"))
                .expectContext("paymentId", "payment-1")
                .expectCompletedStep("processPayment")
                .expectStatus(SagaStatus.RUNNING)
                .expectNoOutcomeEvent();
    }

    @Test
    @DisplayName("compensation path: missing stock refunds the payment")
    void missingStockRefundsThePayment() {
        SagaFixture.of(OrderProcessingSaga.class).build()
                .given(new OrderCreatedEvent("o-2", AMOUNT), new PaymentProcessedEvent("payment-2", "o-2", AMOUNT))
                .when(new StockUnavailableEvent("o-2"))
                .expectCompensations("compensatePayment")
                .expectCommands(new RefundPaymentCommand("saga-1", "payment-2", AMOUNT))
                .expectCompensatedAfter("rejectOrder")
                .expectOutcomeEvent(SagaCompensated.class, compensated ->
                        compensated.trigger().kind() == CompensationTriggerKind.FAILURE_OUTCOME
                                && compensated.trigger().stepName().equals("rejectOrder"));
    }
}
```

Source: `saga-forge-example/src/test/java/io/github/gkosharovdev/sagaforge/example/OrderProcessingSagaFixtureTest.java`.

Given events run exactly like the event under test, but only what the event under test causes counts for the
expectations. A fixture is one scenario: a later `when` continues from the state the earlier ones reached. Saga ids
are `saga-1`, `saga-2`, ..., so command identities and commands carrying the saga id are predictable.

## Handler mode (handlers and aggregates run)

```java
class OrderSagaFixtureTest {

    private final PaymentProvider provider = new PaymentProvider();
    private final SagaFixture fixture = SagaFixture.of(OrderProcessingSaga.class, Order.class)
            .handlers(new PaymentService(provider))
            .build();

    @Test
    @DisplayName("an in-stock order is paid for and completed in one call")
    void completes() {
        BigDecimal amount = new BigDecimal("25.00");

        fixture.givenAggregates(Order.create("o-1", true))
                .when(new OrderCreatedEvent("o-1", amount))
                .expectCommands(new ProcessPaymentCommand("o-1", amount), new ReserveStockCommand("o-1"))
                .expectContext("orderAmount", "25.00")
                .expectEndedWith("completeOrder")
                .expectOutcomeEvent(SagaCompleted.class, completed -> completed.outcomeStep().equals("completeOrder"));

        assertThat(fixture.aggregate(Order.class, "o-1").orElseThrow().status()).isEqualTo(Order.Status.COMPLETED);
        assertThat(provider.charges()).containsValue(amount);
    }

    @Test
    @DisplayName("an out-of-stock order is refunded")
    void refunds() {
        fixture.givenAggregates(Order.create("o-2", false))
                .when(new OrderCreatedEvent("o-2", new BigDecimal("9.50")))
                .expectCompensations("compensatePayment")
                .expectCompensatedAfter("rejectOrder")
                .expectStatus(SagaStatus.COMPENSATED)
                .expectOutcomeEvent(SagaCompensated.class,
                        compensated -> compensated.trigger().stepName().equals("rejectOrder"));

        assertThat(provider.refunds()).containsValue(new BigDecimal("9.50"));
    }
}
```

Source: `saga-forge-example-spring/src/test/java/io/github/gkosharovdev/sagaforge/example/spring/OrderSagaFixtureTest.java`.
This tests the Spring application's saga with its own `@Service` built by hand: no Spring context.

- `SagaFixture.of(SagaClass.class, AggregateClass.class, ...)` registers the model classes.
- `handlers(...)` runs the `@CommandHandler`, `@AggregateLoader` and `@AggregateSaver` methods of the objects passed,
  and the handlers of registered `@Aggregate` classes. A command whose handler is not registered is only recorded.
- Aggregates without a loader/saver live in an in-memory store: seed with `givenAggregates(...)`, read with
  `fixture.aggregate(type, id)`.
- Sagas with constructor dependencies: `sagaObjects(MySaga.class, () -> new MySaga(collaborator))`.

## Retries and failures

```java
@Test
@DisplayName("retried payment: two provider timeouts, one charge, the same idempotency key")
void retriedPayment() {
    PaymentProvider provider = new PaymentProvider();
    provider.timeOutNext(2);
    SagaFixture fixture = SagaFixture.of(OrderProcessingSaga.class).handlers(new PaymentService(provider)).build();

    Then then = fixture.when(new OrderCreatedEvent("o-3", AMOUNT))
            .expectAttempts("handleOrderCreated", 3)
            .expectCommands(new ProcessPaymentCommand("o-3", AMOUNT), new ReserveStockCommand("o-3"));

    assertThat(then.result().allAttempts()).filteredOn(c -> c.command() instanceof ProcessPaymentCommand)
            .extracting(RecordedCommand::commandId).hasSize(3).containsOnly(then.result().commands().get(0)
                    .commandId());
    assertThat(provider.charges()).hasSize(1);
}
```

Source: `saga-forge-example/src/test/java/io/github/gkosharovdev/sagaforge/example/OrderProcessingSagaFixtureTest.java`.

- Retry waits advance `fixture.clock()` instead of sleeping.
- `failCommand(type, () -> exception)` fails every handling of a command type; add a count to fail the next n, or a
  predicate to match content. Failures are classified by the runtime's rules (`TransientFailure`, `FinalFailure`,
  `retryOn`).
- `result().commands()` holds the commands of the attempts that committed; `result().allAttempts()` every attempt.

### A failing outbox command

An outbox command that fails is treated as the in-memory transport treats it: a `FinalFailure` is given up on after one
attempt, any other failure after `outboxCommandAttempts(n)` attempts (default 1, the transport's `max-attempts` in
production). The saga that sent it then compensates in the same `when` step, and the outcome event's trigger has kind
`COMMAND_FAILED`.

```java
@Test
@DisplayName("a capture refused for good gives the stock back and cancels the order, as an impossible delivery does")
void refusedCaptureCancelsOrder() {
    SagaFixture refusing = SagaFixture.of(FulfilmentSaga.class)
            .register(LogisticsService.class, PaymentService.class, InventoryService.class)
            .failCommand(CapturePaymentCommand.class, AuthorizationExpired::new)
            .build();

    refusing.given(CONFIRMED)
            .when(new ShipmentDispatchedEvent("shipment-1", "o-1"))
            .expectCompensations("cancelOrder")
            .expectCommand(ReleasePaymentCommand.class, release -> release.paymentId().equals("payment-1"))
            .expectCommand(CancelOrderCommand.class, cancel -> cancel.orderId().equals("o-1"))
            .expectCompensatedAfter("onShipmentDispatched")
            .expectFailure(AuthorizationExpired.class, FailureClassification.FINAL)
            .expectOutcomeEvent(SagaCompensated.class, compensated ->
                    compensated.trigger().kind() == CompensationTriggerKind.COMMAND_FAILED
                            && CapturePaymentCommand.class.getName().equals(compensated.trigger().commandType()));
}
```

Source: `saga-forge-example/src/test/java/io/github/gkosharovdev/sagaforge/example/checkout/FulfilmentSagaFixtureTest.java`.

`result().outboxFailures()` still lists every failed attempt; `result().commands()` leaves out the failed command.

### Redeliver or discard a given-up command

The fixture keeps every outbox command it gave up on, as the message store keeps it. `fixture.messages()` lists, finds,
redelivers and discards them by the rules production applies (see
[Operations](operations.md#redeliver-or-discard-a-set-aside-message)): a saga's command whose saga compensated is
refused `SENDER_REACTED`. `whenMessageOperator(...)` runs the operator action and returns expectations over what it
caused; a redelivered command is delivered before the call returns:

```java
    attached
        .fixture()
        .whenMessageOperator(messages -> assertThat(messages.discard(id, ALICE).applied()).isTrue())
        .expectCommandDiscarded(SendWelcome.class)
        .expectNoCommandSetAside();
```

Source: `saga-forge-test/src/test/java/io/github/gkosharovdev/sagaforge/test/MessageOperationsFixtureTest.java`.

A message's id is its command id's value; `messages().list(MessageListing.builder().build())` shows the set-aside ones.
A redelivery that fails again shows as `expectCommandSetAside(...)`. `reset()` forgets every kept command.

## Deadlines

The fixture's clock only moves when the test says so. `whenTimeElapses(Duration)` and `whenTimeReaches(Instant)` move
it, then deliver every deadline and scheduled command due by then, earliest first, until nothing is due.
`given(...).givenTimeElapses(...)` lets time pass in the history. `when(event)` delivers nothing that is merely due.

```java
    @Test
    @DisplayName("a dispatch in time stops the deadline; three hours later the saga still waits for the delivery")
    void dispatchInTimeStopsTheDeadline() {
        fixture.given(CONFIRMED)
                .when(new ShipmentDispatchedEvent("shipment-1", "o-1"))
                .expectNoOpenDeadline("courierAssignment");

        fixture.whenTimeElapses(Duration.ofHours(3)).expectNoCommands();
        assertThat(fixture.instance(FulfilmentSaga.class, "o-1").status()).isEqualTo(SagaStatus.RUNNING);
    }
```

Source: `saga-forge-example/src/test/java/io/github/gkosharovdev/sagaforge/example/checkout/FulfilmentSagaFixtureTest.java`.

- `Builder.property(key, value)` sets what a `${key:default}` duration reads:
  `SagaFixture.of(FulfilmentSaga.class).property("checkout.courier-assignment", "PT45M")`.
- `InstanceView.openDeadlines()` maps each open deadline's name to its id and due time.
- A timeout step that compensates shows `DEADLINE_EXPIRED` as the outcome event's trigger kind, with the deadline's
  name. [Deadlines](deadlines.md#testing) has the payment-window test.

## Expectations

| Method | Checks |
|---|---|
| `expectCommands(Object...)` | exactly these commands, in order (`equals`) |
| `expectCommandsMatching(Predicate...)` / `expectCommand(Class, Predicate)` / `expectNoCommands()` | commands by predicate / at least one match / none |
| `expectHandled()` / `expectUnhandled()` / `expectStarted()` | some / no instance handled the event / it started the instance |
| `expectOutcome(HandlingOutcome)` | `WAITING`, `COMPLETED`, `DUPLICATE`, `DUPLICATE_START`, `UNMATCHED`, ... |
| `expectCompletedStep(String)` / `expectAttempts(String, int)` | the step completed / how often its unit of work ran |
| `expectStatus(SagaStatus)` / `expectEndedWith(String)` / `expectCompensatedAfter(String)` | final status / `COMPLETED` at that `@EndSaga` / `COMPENSATED` after that trigger |
| `expectCompensations(String...)` | these compensations ran, in order |
| `expectFailure(Class, FailureClassification)` | the recorded failure |
| `expectContext(String, Object)` / `expectNoContext(String)` | a `SagaContext` value or its absence |
| `expectAssociation(String, String)` | the instance has that association: its start one or one a step added with `associateWith` |
| `expectOutcomeEvent(Class, Predicate)` / `expectOutcomeEvent(Class)` / `expectNoOutcomeEvent()` | exactly one outcome event (`SagaCompleted`, `SagaFailed`, `SagaCompensated`) of that type matching / of that type / none |
| `expectOpenDeadline(String)` / `expectNoOpenDeadline(String)` | the deadline is open (started, neither expired nor cancelled), or not |
| `expectDeadlineExpired(String)` / `expectDeadlineIgnored(String)` | the deadline came due and its `@DeadlineExpired` step ran / came due but the instance no longer waited on it |
| `instance(Class, String)` | switch to the instance with that association value (several sagas reacting) |
| `result()` | the `EventResult`, for your own assertions |

## Outcome events

When a saga ends, the runtime records one outcome event: `SagaCompleted`, `SagaFailed` or `SagaCompensated`. The
fixture collects the ones the event under test caused; `expectOutcomeEvent` checks that exactly one was committed and
that it matches, and `expectNoOutcomeEvent` that the saga is still running.

```java
    @Test
    @DisplayName("completion: the order's completion ends the saga and announces SagaCompleted")
    void completionIsAnnounced() {
        SagaFixture.of(OrderProcessingSaga.class).build()
                .given(new OrderCreatedEvent("o-4", AMOUNT), new PaymentProcessedEvent("payment-4", "o-4", AMOUNT))
                .when(new OrderCompletedEvent("o-4"))
                .expectEndedWith("completeOrder")
                .expectOutcomeEvent(SagaCompleted.class, completed -> completed.outcomeStep().equals("completeOrder")
                        && completed.associations().get("orderId").equals("o-4"));
    }

    @Test
    @DisplayName("start-step failure: the payment keeps timing out, the saga fails and announces SagaFailed")
    void startFailureIsAnnounced() {
        PaymentProvider provider = new PaymentProvider();
        provider.timeOutNext(10);
        SagaFixture fixture = SagaFixture.of(OrderProcessingSaga.class).handlers(new PaymentService(provider)).build();

        fixture.when(new OrderCreatedEvent("o-5", AMOUNT))
                .expectStatus(SagaStatus.FAILED)
                .expectOutcomeEvent(SagaFailed.class, failed -> failed.failedStep().equals("handleOrderCreated")
                        && failed.classification() == FailureClassification.EXHAUSTED && failed.attempts() == 3);
    }
```

Source: `saga-forge-example/src/test/java/io/github/gkosharovdev/sagaforge/example/OrderProcessingSagaFixtureTest.java`.

With a chosen `instance(...)`, only that instance's outcome event counts. `result().outcomeEvents()` lists them for
your own assertions. Build the fixture with `outcomeEvents(false)` to match an application that switched them off.

## A jMolecules domain

A model marked with jMolecules (see [Vocabularies](vocabularies.md)) passes its `DomainTypes` to the builder, and an
aggregate that holds its events gets its `AggregateEventSource`, which takes effect where aggregate handlers run
(`handlers(...)` mode or `handleAggregates`):

```java
  private SagaFixture fixture() {
    return SagaFixture.of(OrderProcessingSaga.class, Order.class)
        .domainTypes(DomainTypes.of(new JMoleculesDomainTypeResolver()))
        .handlers(payments)
        .aggregateEventSource(new OrderEventSource())
        .build();
  }
```

Source: `saga-forge-example-jmolecules/src/test/java/io/github/gkosharovdev/sagaforge/example/jmolecules/OrderProcessingSagaFixtureTest.java`.

The fixture has no Spring, so events that Spring would publish (Spring Data `@DomainEvents` on save) do not reach the
saga in a fixture test: register an event source for such an aggregate in the test.

## What the fixture catches before production

- An invalid model fails `build()` with the same `SagaRuntimeStartupException` as production
  ([Validation rules](validation-rules.md)).
- A `SagaContext` value Postgres cannot store (a `BigDecimal`, say) fails the test at the step that wrote it, with
  `Store it as a String (for example amount.toPlainString())`.

## Gotchas

- One event at a time on the test thread: no concurrency, leases or cross-aggregate ordering, and a failing outbox
  command is delivered again at once, without the transport's backoff.
- In record mode, a saga that sends an `@Command(delivery = OUTBOX)` command needs the handler's class registered
  (`register(HandlerClass.class)`), or `build()` fails rule R23.
- A `Long` stays a `Long` in the fixture, while Postgres reads a small one back as `Integer`.
- Aggregates without a no-argument constructor are not copied by the in-memory store, so a rolled-back change to one
  stays visible.

To test the whole Spring application, services and listeners included, without a database, see
[Spring context tests](spring-context-tests.md).

The full API is in the [fixture README](../../saga-forge-test/README.md) and the
[Javadoc](https://javadoc.io/doc/io.github.gkosharovdev/saga-forge-test).
