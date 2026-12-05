# Saga Forge

[![CI](https://github.com/gkosharovdev/saga-forge/actions/workflows/ci.yml/badge.svg?branch=master)](https://github.com/gkosharovdev/saga-forge/actions/workflows/ci.yml)
[![Release](https://github.com/gkosharovdev/saga-forge/actions/workflows/release.yml/badge.svg)](https://github.com/gkosharovdev/saga-forge/actions/workflows/release.yml)
[![Maven Central](https://img.shields.io/maven-metadata/v?metadataUrl=https%3A%2F%2Frepo1.maven.org%2Fmaven2%2Fio%2Fgithub%2Fgkosharovdev%2Fsaga-forge-core%2Fmaven-metadata.xml&label=Maven%20Central)](https://central.sonatype.com/namespace/io.github.gkosharovdev)
[![Javadoc](https://javadoc.io/badge2/io.github.gkosharovdev/saga-forge-core/javadoc.svg)](https://javadoc.io/doc/io.github.gkosharovdev/saga-forge-core)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE)
[![Java](https://img.shields.io/badge/Java-21-orange)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1-6DB33F)](saga-forge-spring-boot-starter/README.md)
[![OpenTelemetry](https://img.shields.io/badge/OpenTelemetry-instrumented-425CC7)](#observability)
[![OpenSSF Scorecard](https://api.securityscorecards.dev/projects/github.com/gkosharovdev/saga-forge/badge)](https://securityscorecards.dev/viewer/?uri=github.com/gkosharovdev/saga-forge)

Declarative, DDD-native saga orchestration for Spring applications.

Saga Forge lets you *forge* a saga as a plain Java class annotated with `@Saga`. Each step is a
method that reacts to a domain **event** and dispatches **commands** through a `CommandGateway` to
`@CommandHandler` methods on aggregates or services. The framework correlates events to the right
saga instance, runs the steps triggered within one unit of work together (all of them commit or none
do), persists each step's status and the saga's `SagaContext` values, and waits between units of
work for events from outside. A step can declare a retry policy for transient failures, and every command it
sends carries a stable identity, so a retried or redelivered step never applies a command's effect twice.
When the process fails after earlier units of work committed, a business failure marked with `@StartCompensation`
or a final technical failure, Saga Forge undoes those steps with their `@SagaCompensation` methods, most recent
first, each in its own unit of work. A step can start a named deadline; if the awaited event does not arrive in time,
a timeout step runs instead, and leaving `RUNNING` cancels every deadline still open. A step can also schedule a
command for later through the same `CommandGateway`. You write steps; Saga Forge forges the process around them.

The example is a web shop's checkout: hold the stock at Inventory, authorise the card at Payments, confirm the order.

```java
@Saga
public class CheckoutSaga {

    @SagaId
    private String sagaId;

    private SagaContext context;

    private CommandGateway commandGateway;

    // Inventory answers later: ReserveStockCommand is an outbox command, sent once this step commits.
    @StartSaga
    @SagaStep(associationProperty = "orderId")
    public void onOrderPlaced(OrderPlacedEvent event) {
        context.putState("orderId", event.orderId());
        context.putState("amount", event.amount().toPlainString());
        context.putState("paymentWindow", event.express() ? "PT10M" : "PT30M");
        commandGateway.send(new ReserveStockCommand(event.orderId(), event.lines()));
    }

    // The provider answers within the call; a timeout is transient, so this unit of work runs up to 3 times.
    // The customer now has the payment window, read from the SagaContext, to pass the card challenge.
    @SagaStep(associationProperty = "orderId",
            retry = @RetryPolicy(maxAttempts = 3, initialBackoffMillis = 200, multiplier = 2.0))
    @StartDeadline(name = "paymentWindow", durationFrom = "paymentWindow")
    public void onStockReserved(StockReservedEvent event) {
        context.putState("reservationId", event.reservationId());
        commandGateway.send(new AuthorizePaymentCommand(event.orderId(), amount()));
    }

    // Outcome "confirmed". The order records OrderConfirmedEvent, which starts FulfilmentSaga.
    @EndSaga
    @SagaStep(associationProperty = "orderId")
    public void onPaymentAuthorized(PaymentAuthorizedEvent event) {
        String reservationId = context.getState("reservationId", String.class).orElseThrow();
        commandGateway.send(new ConfirmOrderCommand(event.orderId(), reservationId, event.paymentId()));
    }

    // Failure outcome: an item is out of stock.
    @StartCompensation
    @SagaStep(associationProperty = "orderId")
    public void onStockUnavailable(StockUnavailableEvent event) {
        context.putState("unavailableSku", event.sku());
    }

    // Failure outcome: the card was declined.
    @StartCompensation
    @SagaStep(associationProperty = "orderId")
    public void onPaymentDeclined(PaymentDeclinedEvent event) {
        context.putState("declineReason", event.reason());
    }

    // Failure outcome: the customer abandoned the card challenge and the payment window closed.
    @StartCompensation
    @DeadlineExpired("paymentWindow")
    @SagaStep
    public void onPaymentWindowExpired(DeadlineReached deadline) {
        context.putState("timedOutAt", deadline.dueAt().toString());
    }

    // Undoes the step that sent ReserveStockCommand, whatever ended the checkout. Inventory releases
    // whatever it holds for the order, nothing if it holds nothing.
    @SagaCompensation(forStep = "onOrderPlaced")
    public void cancelCheckout(CompensationTrigger trigger) {
        Order.RejectionReason reason;
        if (trigger.kind() == CompensationTriggerKind.DEADLINE_EXPIRED) {
            reason = Order.RejectionReason.PAYMENT_TIMED_OUT;
        } else if ("onStockUnavailable".equals(trigger.stepName())) {
            reason = Order.RejectionReason.OUT_OF_STOCK;
        } else {
            reason = Order.RejectionReason.PAYMENT_NOT_AUTHORIZED;
        }
        commandGateway.send(new ReleaseStockCommand(orderId()));
        commandGateway.send(new RejectOrderCommand(orderId(), reason));
    }

    // orderId() and amount() read the SagaContext; the amount is kept as a string, a JSON scalar.
}
```

Source: `saga-forge-example/src/main/java/io/github/gkosharovdev/sagaforge/example/checkout/CheckoutSaga.java`.

The commands land on plain classes that extend and implement no Saga Forge type. A handler that calls an outside
system asks for the command's identity and passes it on as that system's idempotency key. The identity is the same on
every retry and every redelivery, so the customer is never charged twice:

```java
public class PaymentService {

    @CommandHandler
    public void handle(AuthorizePaymentCommand command, CommandId commandId) {
        provider.authorize(commandId.value(), command.amount()).ifPresentOrElse(
                paymentId -> DomainEvents.record(
                        new PaymentAuthorizedEvent(paymentId, command.orderId(), command.amount())),
                () -> DomainEvents.record(new PaymentDeclinedEvent("declined-" + commandId.value(),
                        command.orderId(), provider.declineReason())));
    }
}
```

The order is an `@Aggregate` that the gateway loads by the command's `@AggregateIdentifier`, invokes, and saves:

```java
@Aggregate
public class Order {

    @AggregateIdentifier
    private final String orderId;

    @CommandHandler
    public void handle(ConfirmOrderCommand command) {
        requireStatus(Status.PLACED);
        status = Status.CONFIRMED;
        DomainEvents.record(new OrderConfirmedEvent(orderId, lines, deliveryAddress, command.reservationId(),
                command.paymentId()));
    }
}
```

The application saves the order and publishes `OrderPlacedEvent`, which starts the first unit of work. It runs
`onOrderPlaced` and commits with `ReserveStockCommand` stored in the outbox; the saga waits `RUNNING`. Inventory's
`StockReservedEvent` starts the second unit of work: `onStockReserved` authorises the payment in the same transaction,
the handler records `PaymentAuthorizedEvent`, and the `@EndSaga` step `onPaymentAuthorized` confirms the order. No
checkout step takes `OrderConfirmedEvent`, so it leaves through the outbox and starts the next saga.

When things go wrong:

| What happens | What runs | Saga ends |
|---|---|---|
| An item is out of stock | `onStockUnavailable`, then `cancelCheckout` in its own unit of work | `COMPENSATED` |
| The card is declined | `onPaymentDeclined`, then `cancelCheckout`: the stock is released, the order rejected | `COMPENSATED` |
| No answer within the payment window (30 minutes, 10 for express) | `onPaymentWindowExpired`, then `cancelCheckout`: the order is rejected `PAYMENT_TIMED_OUT` | `COMPENSATED` |
| The provider times out | `onStockReserved`'s unit of work again, up to 3 times, with the same idempotency key | as if it had not happened |
| Retries run out, or a `FinalFailure` | `cancelCheckout` for the step that committed | `COMPENSATED` |
| An unmarked exception | the unit of work rolls back | `FAILED` |
| A compensation fails | nothing retries it; the stored instance shows what was undone | `COMPENSATION_FAILED` |
| Inventory's event arrives twice | nothing: the step already completed | reported `DUPLICATE` |

`OrderConfirmedEvent` starts the second saga of the example, `FulfilmentSaga`, which waits days for the parcel as
easily as checkout waits seconds for Inventory:

```text
OrderConfirmedEvent ─► RequestShipment ─► ShipmentDispatchedEvent ─► CapturePayment, CommitStock ─► ShipmentDeliveredEvent
   (@StartSaga)                                                                                       (@EndSaga)
                                      └─► DeliveryImpossibleEvent (@StartCompensation) ─► cancelOrder: refund or void, restock, cancel
                                      └─► deadline courierAssignment expires (@StartCompensation) ─► cancelOrder
```

`onOrderConfirmed` starts the `courierAssignment` deadline, two hours unless the property
`checkout.courier-assignment` says otherwise, and `cancelledBy = "onShipmentDispatched"` closes it when the parcel
leaves in time. Deadlines are messages with a due time in the durable message store, so they survive a restart; an
overdue deadline runs once the application is back. A fixture test moves time on with `whenTimeElapses`:

```java
fixture.given(CONFIRMED)
        .whenTimeElapses(Duration.ofHours(2))
        .expectDeadlineExpired("courierAssignment")
        .expectCompensations("cancelOrder")
        .expectCommands(new CancelOrderCommand("o-1", "no courier assigned"),
                new ReleasePaymentCommand("o-1", "payment-1"),
                new ReleaseStockCommand("o-1"))
        .expectCompensatedAfter("onCourierNotAssigned")
        .expectOutcomeEvent(SagaCompensated.class);
```

Source: `saga-forge-example/src/test/java/io/github/gkosharovdev/sagaforge/example/checkout/FulfilmentSagaFixtureTest.java`.

Both sagas, every failure path and their tests are in
[docs/use-cases.md](docs/use-cases.md#1-ordering-and-checkout-checkoutsaga-and-fulfilmentsaga).

Loading and saving aggregates stays in your code, through `@AggregateLoader`/`@AggregateSaver` methods, or, in a
Spring Boot application, goes through the aggregate's Spring Data repository.

Nothing in these classes imports a datastore driver, a Kafka client, or a transaction manager. Those
are cross-cutting concerns Spring Boot autoconfiguration wires up for you based on what it finds on
the classpath — see [docs/architecture.md](docs/architecture.md).

## Why

Multi-aggregate business transactions (the kind that touch an Order, a stock reservation, a card
payment and a shipment in one logical flow) are usually hand-rolled as one large service method.
That method can't tell you which step failed, can't resume safely after a crash, can't retry only
the step that needs retrying, and silently drifts out of sync with its own side effects whenever a
"successful" step is recorded despite a rolled-back business change. Saga Forge exists to make the
process itself a first-class, inspectable, durable thing — without forcing teams onto a heavyweight
workflow engine or a non-Java DSL.

The design is distilled from running exactly this pattern in production (see
[docs/use-cases.md](docs/use-cases.md) for the worked examples) and generalizing it into a reusable
library instead of re-plumbing it per service.

## Design principles

1. **Declarative, not imperative.** You describe *which* event triggers each step and *which*
   commands it dispatches. You never write the orchestration loop or the correlation lookup.
2. **DDD-native.** Sagas coordinate **aggregates** by dispatching **commands** to their
   `@CommandHandler`s and reacting to the **events** those handlers record. Steps may consult **projections** (read models) to enrich a command, but a saga never
   reaches into another aggregate's internals. Saga Forge is the home for cross-aggregate **policy**
   — "when X happens, Y should happen" — that doesn't belong inside any single aggregate.
3. **Event-driven transport, orchestrated process.** Steps are triggered by events (Kafka or Spring
   application events) — this is choreography-shaped at the transport level. But the saga keeps a
   durable, single process-level state machine per instance, so you always have one place to ask
   "where is this process, and why." That's orchestration layered on an event-driven substrate, not
   a contradiction.
4. **Truthful state, always.** All steps triggered in a unit of work commit together with their
   step status, so a step is never recorded as completed unless its business effect committed.
   `SagaContext` values are stored separately and survive a rollback.
5. **Zero-ceremony infrastructure.** You pick a starter dependency (Postgres, MySQL, MongoDB) and a
   transport dependency (Kafka or in-memory), and autoconfiguration does the rest. There is no
   `SagaRuntimeConfig` to hand-assemble.
