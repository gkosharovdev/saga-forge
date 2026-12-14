# Recipes

Each recipe is copied from compiling code in this repository; the source file is named under each snippet (Javadoc
and imports trimmed, code unchanged). Paths are relative to the repository root. Annotations are in
`io.github.gkosharovdev.sagaforge.core.annotation`.

- [1. Several aggregates in one saga-scoped unit of work](#1-several-aggregates-in-one-saga-scoped-unit-of-work)
- [2. Compensation](#2-compensation)
- [3. Retry and idempotent handlers](#3-retry-and-idempotent-handlers)
- [4. Outbox commands](#4-outbox-commands)
- [5. Bounded-context modules in one Spring Boot monolith](#5-bounded-context-modules-in-one-spring-boot-monolith)
- [6. Reacting to how a saga ended](#6-reacting-to-how-a-saga-ended)
- [7. Resilience4j inside a command handler](#7-resilience4j-inside-a-command-handler)
- [8. A second business key](#8-a-second-business-key)

## 1. Several aggregates in one saga-scoped unit of work

**Problem**: an order's payment and its stock reservation must commit together or not at all.

**Pattern**: chain steps through events. A step sends a command; its handler records an event; when that event triggers
a further step of the *same* instance, that step runs in the *same* unit of work. The unit of work commits at the first
`@EndSaga` step, at a `@StartCompensation` step, or when no queued event is left for the instance. Any exception on the
way rolls everything back: both aggregates, the step records and the recorded events.

The saga (`OrderProcessingSaga`, shown in full in [Getting started](getting-started.md#3-a-saga)):
`handleOrderCreated` sends `ProcessPaymentCommand`, `processPayment` reacts to `PaymentProcessedEvent` and sends
`ReserveStockCommand`, `completeOrder` (`@EndSaga`) reacts to `OrderCompletedEvent`.

The first handler is a service bean; it records the event that continues the saga:

```java
@Service
public class PaymentService {

    private final PaymentProvider provider;

    public PaymentService(PaymentProvider provider) {
        this.provider = provider;
    }

    @CommandHandler
    public void handle(ProcessPaymentCommand command, CommandId commandId) {
        String paymentId = provider.charge(commandId.value(), command.amount());
        DomainEvents.record(new PaymentProcessedEvent(paymentId, command.orderId(), command.amount()));
    }

    @CommandHandler
    public void handle(RefundPaymentCommand command) {
        provider.refund(command.paymentId(), command.amount());
    }
}
```

Source: `saga-forge-example-spring/src/main/java/io/github/gkosharovdev/sagaforge/example/spring/PaymentService.java`.

The event belongs to the `Payment` aggregate but correlates by `orderId`; the aggregate can be a marker class when its
state lives elsewhere:

```java
@DomainEvent(aggregate = Payment.class)
public record PaymentProcessedEvent(@AggregateIdentifier String paymentId, String orderId, BigDecimal amount) {
}

@Aggregate
public class Payment {

    @AggregateIdentifier
    private String paymentId;
}
```

Source: `saga-forge-example-spring/src/main/java/io/github/gkosharovdev/sagaforge/example/spring/events/PaymentProcessedEvent.java`,
`Payment.java`.

The second handler is an instance method of the `Order` aggregate (see [Getting started](getting-started.md#3-a-saga));
the command carries the aggregate's identity so the runtime can load it:

```java
@Command
public record ReserveStockCommand(@AggregateIdentifier String orderId) {
}
```

Source: `saga-forge-example-spring/src/main/java/io/github/gkosharovdev/sagaforge/example/spring/commands/ReserveStockCommand.java`.

A check that throws in a later step rolls back the whole chain, here including the payment:

```java
@SagaStep(associationProperty = "orderId")
public void processPayment(PaymentProcessedEvent event) {
    BigDecimal orderAmount = amount();
    if (orderAmount.compareTo(event.amount()) != 0) {
        throw new IllegalStateException("Payment " + event.paymentId() + " of " + event.amount()
                + " does not match order amount " + orderAmount);
    }
    context.putState("paymentId", event.paymentId());
    commandGateway.send(new ReserveStockCommand(event.orderId()));
}
```

Source: `saga-forge-example-spring/.../OrderProcessingSaga.java`.

Notes:

- An unmarked exception ends the saga `FAILED` with nothing committed in that unit of work. Effects outside the
  database (a call to a payment provider) are not rolled back: make them idempotent (recipe 3).
- `SagaContext` values written before the failure stay readable.

## 2. Compensation

**Problem**: after the payment committed, the stock turns out to be unavailable; the payment must be refunded.

**Pattern**: model the business failure as an **event** recorded by the aggregate, handle it in a `@StartCompensation`
step, and map an undo method to each step that must be reversed with `@SagaCompensation(forStep = "<step method
name>")`. Compensations run after the failure step commits, most recently completed step first, each in its own unit
of work. They get no event: keep what they need in `SagaContext`.

The aggregate records the failure instead of throwing:

```java
@CommandHandler
public void handle(ReserveStockCommand command) {
    if (status != Status.CREATED) {
        throw new IllegalStateException("Order " + orderId + " is already " + status);
    }
    if (!inStock) {
        status = Status.OUT_OF_STOCK;
        DomainEvents.record(new StockUnavailableEvent(orderId));
        return;
    }
    status = Status.COMPLETED;
    DomainEvents.record(new OrderCompletedEvent(orderId));
}
```

Source: `saga-forge-example/src/main/java/io/github/gkosharovdev/sagaforge/example/Order.java`.

```java
@DomainEvent(aggregate = Order.class)
public record StockUnavailableEvent(@AggregateIdentifier String orderId) {
}
```

Source: `saga-forge-example-spring/src/main/java/io/github/gkosharovdev/sagaforge/example/spring/events/StockUnavailableEvent.java`.

The saga's failure step and the compensation of `processPayment`:

```java
@StartCompensation
@SagaStep(associationProperty = "orderId")
public void rejectOrder(StockUnavailableEvent event) {
    // The trigger records why; the compensation reads what it needs from the SagaContext.
}

@SagaCompensation(forStep = "processPayment")
public void compensatePayment(CompensationTrigger trigger) {
    String paymentId = context.getState("paymentId", String.class).orElseThrow();
    commandGateway.send(new RefundPaymentCommand(sagaId, paymentId, amount()));
}
```

Source: `saga-forge-example/src/main/java/io/github/gkosharovdev/sagaforge/example/OrderProcessingSaga.java`.

The refund handler passes its `CommandId` on, because a compensation interrupted by a crash runs again:

```java
@CommandHandler
public void handle(RefundPaymentCommand command, CommandId commandId) {
    provider.refund(commandId.value(), command.paymentId(), command.amount());
}
```

Source: `saga-forge-example/src/main/java/io/github/gkosharovdev/sagaforge/example/PaymentService.java`.

Outcome: `rejectOrder` commits, the instance is `COMPENSATING`, `compensatePayment` runs, the instance ends
`COMPENSATED` with `rejectOrder` as its trigger.

What starts compensation, and what does not:

| Situation | Result |
|---|---|
| A `@StartCompensation` step committed | compensate every other completed step → `COMPENSATED` |
| A step throws an exception implementing `FinalFailure`, after an earlier unit of work committed | compensate → `COMPENSATED` |
| A transient failure runs out of attempts (`EXHAUSTED`), after an earlier unit of work committed | compensate → `COMPENSATED` |
| Any failure while nothing committed yet | nothing to undo → `FAILED` |
| An unmarked exception (`UNCLASSIFIED`) | no compensation → `FAILED`, committed effects stay |
| A compensation throws | never retried → `COMPENSATION_FAILED` |

A `FinalFailure` is a marker interface on your exception class:

```java
public final class CourierRejected extends RuntimeException implements FinalFailure {
    public CourierRejected(String message) {
        super(message);
    }
}
```

Source: `saga-forge-runtime/src/test/java/io/github/gkosharovdev/sagaforge/runtime/fixtures/retry/CourierRejected.java`.

## 3. Retry and idempotent handlers

**Problem**: the payment provider sometimes times out; retrying must never charge twice.

**Pattern**: classify the failure as transient (exception implements `TransientFailure`, or is listed in
`retryOn`), give the step a `@RetryPolicy`, and have every handler that calls an outside system take a `CommandId`
parameter and pass `commandId.value()` on as the idempotency key. A retry re-runs the whole unit of work; every command
keeps its identity across retries and redeliveries.

```java
public class PaymentGatewayTimeoutException extends RuntimeException implements TransientFailure {

    public PaymentGatewayTimeoutException(String message) {
        super(message);
    }
}
```

Source: `saga-forge-example/src/main/java/io/github/gkosharovdev/sagaforge/example/PaymentGatewayTimeoutException.java`.

```java
@StartSaga
@SagaStep(associationProperty = "orderId", retry = @RetryPolicy(maxAttempts = 3, initialBackoffMillis = 200,
        multiplier = 2.0, maxBackoffMillis = 1_000))
public void handleOrderCreated(OrderCreatedEvent event) {
    context.putState("orderAmount", event.amount().toPlainString());
    commandGateway.send(new ProcessPaymentCommand(event.orderId(), event.amount()));
}
```

Source: `saga-forge-example/src/main/java/io/github/gkosharovdev/sagaforge/example/OrderProcessingSaga.java`
(up to 3 attempts, 200 ms then 400 ms apart).

```java
@CommandHandler
public void handle(ProcessPaymentCommand command, CommandId commandId) {
    String paymentId = provider.charge(commandId.value(), command.amount());
    DomainEvents.record(new PaymentProcessedEvent(paymentId, command.orderId(), command.amount()));
}
```

Source: `saga-forge-example/src/main/java/io/github/gkosharovdev/sagaforge/example/PaymentService.java`.

The provider honours the key: charging again with a key it has seen returns the first payment:

```java
public String charge(String idempotencyKey, BigDecimal amount) {
    if (declining) {
        throw new PaymentDeclinedException("payment declined for key " + idempotencyKey);
    }
    String paymentId = paymentsByKey.computeIfAbsent(idempotencyKey, key -> "payment-" + key);
    amounts.putIfAbsent(paymentId, amount);
    if (timeoutsLeft > 0) {
        timeoutsLeft--;
        throw new PaymentGatewayTimeoutException("payment provider did not answer for key " + idempotencyKey);
    }
    return paymentId;
}
```

Source: `saga-forge-example/src/main/java/io/github/gkosharovdev/sagaforge/example/PaymentProvider.java`.

A third-party exception you cannot mark goes into `retryOn`:

```java
@SagaStep(associationProperty = "bookingId", retry = @RetryPolicy(maxAttempts = 3, initialBackoffMillis = 200,
        multiplier = 2.0, maxBackoffMillis = 1_000, retryOn = CourierTimeout.class))
public void onCharged(DeliveryCharged event) {
    int tries = context.getState(CONTEXT_TRIES, Integer.class).orElse(0);
    context.putState(CONTEXT_TRIES, tries + 1);
    commandGateway.send(new BookCourier(event.bookingId()));
}
```

Source: `saga-forge-runtime/src/test/java/io/github/gkosharovdev/sagaforge/runtime/fixtures/retry/RetrySaga.java`.

Notes:

- The policy of the **failing step's** unit of work applies (the step whose unit of work was running).
- Waits are in-process and block the delivering thread; the total wait is capped by
  `saga-forge.runtime.max-total-retry-backoff` (30 s by default). No minutes-long or scheduled retries (see
  [Limitations](limitations.md)).
- `SagaContext` writes are not rolled back between attempts (the counter above sees earlier attempts).
- A redelivered event for a step that already completed is reported `DUPLICATE` and runs nothing.
- A command sent from a policy outside any saga gets the same stable `commandId.value()` when it is sent with an
  idempotency key (see [Commands from policies](policies.md)), so the handler keeps one idempotency path.

## 4. Outbox commands

**Problem**: a command's handler must not run inside the sending step's transaction (a slow card charge), and its
failure must not roll the step back.

**Pattern**: mark the command type `@Command(delivery = CommandDelivery.OUTBOX)`. `send` stores the command with the
sender's unit of work, with its `CommandId` assigned at send time; it is handled after that unit of work commits, in a
unit of work of its own, at least once (retried with backoff by the in-memory transport, set aside after
`saga-forge.transport.max-attempts`). It is never handled if the sender rolls back. The handler should pass the
`CommandId` on, since it can run more than once.

```java
@Command(delivery = CommandDelivery.OUTBOX)
public record ChargeCard(@AggregateIdentifier String invoiceId) {
}
```

Source: `saga-forge-transport-inmemory/src/test/java/io/github/gkosharovdev/sagaforge/transport/inmemory/fixtures/ChargeCard.java`.

```java
@Saga
public final class BillingSaga {

    @SagaId
    private String sagaId;

    private CommandGateway commandGateway;

    @StartSaga
    @SagaStep(associationProperty = "invoiceId")
    public void onInvoiceIssued(InvoiceIssued event) {
        commandGateway.send(new ChargeCard(event.invoiceId()));
    }

    @EndSaga
    @SagaStep(associationProperty = "invoiceId")
    public void onCardCharged(CardCharged event) {
        // Outcome step.
    }
}
```

Source: `saga-forge-transport-inmemory/src/test/java/io/github/gkosharovdev/sagaforge/transport/inmemory/fixtures/BillingSaga.java`.

```java
@CommandHandler
public void handle(ChargeCard command, CommandId commandId) {
    charges.add(new Charge(command.invoiceId(), commandId, Thread.currentThread().getName()));
    if (declining) {
        throw new CardDeclined(command.invoiceId());
    }
    if (failures.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
        throw new IllegalStateException("card provider unavailable");
    }
    DomainEvents.record(new CardCharged(command.invoiceId()));
}
```

Source: `saga-forge-transport-inmemory/src/test/java/io/github/gkosharovdev/sagaforge/transport/inmemory/fixtures/CardService.java`.

`onInvoiceIssued` commits with the stored `ChargeCard` (saga `RUNNING`); the transport then runs `CardService.handle`,
whose `CardCharged` event starts the next unit of work and ends the saga.

Notes:

- The handler must be among the registered classes (rule R23); with the starter, a bean in the scanned packages.
- The default `IN_UNIT_OF_WORK` delivery is what you want when the handler's change must commit atomically with the
  step (recipe 1).
- The handler runs inside a local transaction of its own, which commits the consumed mark and any events the handler
  records. A handler that calls a remote system holds that transaction open during the call; recipe 7 says what that
  costs and how to keep it small.
- A command type can carry its own retry budget, `@Command(delivery = OUTBOX, retry = @RetryPolicy(...))` or the
  property `saga-forge.transport.commands[<type>].max-attempts`; see [Failure classification](failure-classification.md).

### When an outbox command fails for good

The sending step has committed, so a failing outbox command cannot roll it back. Instead the saga that sent it is told,
and it compensates:

- The transport retries a failed command with its own backoff (`saga-forge.transport.initial-backoff`,
  `max-backoff`), never the sending step's `@RetryPolicy`. An exception classified final is not retried: marked
  `FinalFailure` anywhere in its cause chain, listed in `saga-forge.failures.final-types`, or judged final by a
  `FailureClassifier` (see [Failure classification](failure-classification.md)).
- When the transport gives up, `FINAL` after one attempt or `EXHAUSTED` after `saga-forge.transport.max-attempts`, it
  hands the failure to the saga runtime, and the message is set aside (`FINAL_FAILURE` or `MAX_ATTEMPTS`) in the same
  transaction as the saga's reaction. In Spring Kafka's terms the transport is the error handler that retries with a
  back-off, and the runtime is its recoverer.
- The instance starts compensation as it does after a `FINAL` step failure: every completed step with a
  `@SagaCompensation`, the sending step included, most recently completed first. The `CompensationTrigger` has kind
  `COMMAND_FAILED`, the sending step as `stepName`, the command's type as `commandType`, and the classification,
  cause type and attempts in `failure()` (never the exception's message). The outcome event (recipe 6) carries the
  same kind and command type.
- A command sent by a compensation that fails for good ends the instance `COMPENSATION_FAILED`, with that
  compensation `FAILED`.
- A report for an instance that has already ended, or that is already compensating, changes nothing: the message is
  only set aside, with the warning `saga.command.failure.ignored`. A command sent outside a saga that fails for good
  is set aside and announced as a `CommandFailed` event in the same transaction (see
  [Failure classification](failure-classification.md)).

```java
public final class CardDeclined extends RuntimeException implements FinalFailure {

    public CardDeclined(String invoiceId) {
        super("card declined for invoice " + invoiceId);
    }
}
```

Source: `saga-forge-transport-inmemory/src/test/java/io/github/gkosharovdev/sagaforge/transport/inmemory/fixtures/CardDeclined.java`.

With `CardService` throwing `CardDeclined`, `ChargeCard` is handled once, `BillingSaga` ends `COMPENSATED` and its
`SagaCompensated` names `ChargeCard` and `onInvoiceIssued`.

A set-aside message waits for an operator. Once the cause is fixed, redeliver it, or discard it so it is never
delivered (see [Operations](operations.md#redeliver-or-discard-a-set-aside-message)). `ChargeCard` here cannot be
redelivered: `BillingSaga` already compensated for it, so the operator discards it. A command sent outside a saga, or
one whose saga ignored the report, can be redelivered.

## 5. Bounded-context modules in one Spring Boot monolith

**Problem**: one Spring Boot application, one Java package (module) per bounded context, integrated through events
only, no broker.

**Pattern**: each module exposes its commands and events as its API; the saga lives in the module that owns the
process; handlers record events with `DomainEvents.record`; application code publishes events the usual Spring way
(`ApplicationEventPublisher`, or a Spring Data aggregate's `@DomainEvents`), and sagas receive those whose type they
have a step for; other modules listen to saga events with Spring Modulith's `@ApplicationModuleListener`.
The starter scans the packages of the `@SpringBootApplication`, so nothing is registered by hand. Events are delivered
through the in-memory transport's message store in your Postgres database (at least once, per-aggregate order,
survives restarts).

Application (three modules: `orders`, `payments`, `notifications`):

```java
@SpringBootApplication(proxyBeanMethods = false)
public class ModulithApp {

    @Bean
    DataSource dataSource() {
        return StarterPostgres.dataSource();
    }

    @Bean
    PlatformTransactionManager transactionManager(DataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }
}
```

Source: `saga-forge-spring-boot-starter/src/test/java/io/github/gkosharovdev/sagaforge/spring/modulith/app/ModulithApp.java`
(the test supplies its `DataSource`; a real application uses `spring.datasource.*`).

`payments` module API: its command, its event and the aggregate the event belongs to:

```java
public final class PaymentEvents {

    private PaymentEvents() {
    }

    @Command
    public record TakePayment(String orderId, BigDecimal amount) {
    }

    @DomainEvent(aggregate = Payment.class)
    public record PaymentTaken(@AggregateIdentifier String paymentId, String orderId, BigDecimal amount) {
    }

    @Aggregate
    public static class Payment {

        @AggregateIdentifier
        private String paymentId;
    }
}
```

Source: `.../spring/modulith/app/payments/PaymentEvents.java`.

`payments` handler, a Spring bean:

```java
@Component
public class PaymentHandler {

    @CommandHandler
    public void handle(TakePayment command, CommandId commandId) {
        DomainEvents.record(new PaymentTaken("payment-" + commandId.value(), command.orderId(), command.amount()));
    }
}
```

Source: `.../spring/modulith/app/payments/PaymentHandler.java`.

`orders` module: its event and the saga that drives the process:

```java
@DomainEvent(aggregate = OrderPlaced.Order.class)
public record OrderPlaced(@AggregateIdentifier String orderId, BigDecimal amount) {

    @Aggregate
    public static class Order {

        @AggregateIdentifier
        private String orderId;
    }
}

@Saga
public class PaymentSaga {

    @SagaId
    private String sagaId;

    private CommandGateway commandGateway;

    @StartSaga
    @SagaStep(associationProperty = "orderId")
    public void onPlaced(OrderPlaced event) {
        commandGateway.send(new TakePayment(event.orderId(), event.amount()));
    }

    @EndSaga
    @SagaStep(associationProperty = "orderId")
    public void onPaid(PaymentTaken event) {
        if (event.amount().signum() < 0) {
            throw new IllegalStateException("negative payment for " + event.orderId());
        }
    }
}
```

Source: `.../spring/modulith/app/orders/OrderPlaced.java`, `.../orders/PaymentSaga.java`.

`notifications` module: reacts to the saga's event after the commit, in its own transaction:

```java
@Component
public class PaymentNotifier {

    @ApplicationModuleListener
    public void on(PaymentTaken event) {
        inTransaction.add(TransactionSynchronizationManager.isActualTransactionActive());
        if (failuresLeft.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw new IllegalStateException("notification failed for " + event.orderId());
        }
        notified.add(event.orderId());
    }
}
```

Source: `.../spring/modulith/app/notifications/PaymentNotifier.java` (test bookkeeping fields omitted).

Starting the process from application code, in the same transaction as your own change (from
`saga-forge-example-spring`):

```java
@Transactional
public void place(String orderId, BigDecimal amount, boolean inStock) {
    orders.save(Order.create(orderId, inStock));
    events.publishEvent(new OrderCreatedEvent(orderId, amount));
}
```

Source: `saga-forge-example-spring/src/main/java/io/github/gkosharovdev/sagaforge/example/spring/OrderPlacement.java`
(`events` is the injected `org.springframework.context.ApplicationEventPublisher`).

Rules for this setup:

- **Publish each event once**, by whichever route suits the code: Spring's `ApplicationEventPublisher` (or Spring
  Data `@DomainEvents`), `DomainEvents.record` in a handler, or Saga Forge's `EventPublisher`. Each saga step and each
  Spring listener receives it once. Inside a saga step or handler, an event published through Spring is recorded in
  that unit of work like `DomainEvents.record`. Don't publish the same event both through Spring and through
  `EventPublisher`: it would be stored twice. Switch the Spring route off with
  `saga-forge.application-events.inbound.enabled=false`.
- Saga events are also published as Spring application events inside the unit of work
  (`saga-forge.application-events.mode=in-transaction`). A plain `@EventListener` therefore runs **inside** the saga's
  transaction and its failure rolls the saga back; other modules should use `@ApplicationModuleListener` or
  `@TransactionalEventListener`.
- With Spring Modulith's JDBC event publication registry on the classpath (`spring-modulith-starter-jdbc`), the
  transport keeps its messages there: one outbox for the application, and
  `ApplicationModules.of(App.class).verify()` keeps passing. A model with deadlines keeps Saga Forge's own log beside
  the registry instead (two logs, written in the same transaction).
- An event that continues a saga instance also reaches every *other* saga type that reacts to it, once.
- Run one application instance per database for now (see [Limitations](limitations.md)).

## 6. Reacting to how a saga ended

When a saga ends, the runtime records `SagaCompleted`, `SagaFailed` or `SagaCompensated` in the same unit of work as
the terminal status ([Operations](operations.md#outcome-events)). A Spring listener that notes failed orders:

```java
@Component
public class FailedOrders {

    private final List<String> orderIds = new CopyOnWriteArrayList<>();

    @TransactionalEventListener
    public void on(SagaFailed failed) {
        if (failed.sagaType().equals(TypeNames.ofSaga(OrderProcessingSaga.class))) {
            orderIds.add(failed.associations().get("orderId"));
        }
    }

    /** @return the failed orders, in the order their failure committed */
    public List<String> orderIds() {
        return List.copyOf(orderIds);
    }
}
```

Source: `saga-forge-example-spring/src/main/java/io/github/gkosharovdev/sagaforge/example/spring/FailedOrders.java`.

Compare `sagaType()` with `TypeNames.ofSaga(YourSaga.class)`, not with the class name: the outcome event carries the
saga's stored name, which is its `@Saga(name)` when it declares one, so a listener that compares class names stops
matching, silently, once the saga moves under its old name ([Renaming and moving types](renaming.md)).

`@TransactionalEventListener` runs after the unit of work that recorded the failure committed; in a Spring Modulith
application `@ApplicationModuleListener` works the same way and retries through Modulith's registry. Testing the
failure with the fixture, with the application's own payment service:

```java
@Test
@DisplayName("a declined payment fails the saga and announces SagaFailed")
void declined() {
    fixture.givenAggregates(Order.create("o-3", true))
            .when(new OrderCreatedEvent("o-3", new BigDecimal("-1.00")))
            .expectStatus(SagaStatus.FAILED)
            .expectOutcomeEvent(SagaFailed.class, failed -> failed.failedStep().equals("handleOrderCreated")
                    && failed.causeType().equals(IllegalArgumentException.class.getName()));
}
```

Source: `saga-forge-example-spring/src/test/java/io/github/gkosharovdev/sagaforge/example/spring/OrderSagaFixtureTest.java`.

Rules:

- An outcome event is not a domain event: a saga step cannot take one. Start follow-up work from a listener (publish a
  domain event or send a command from there).
- Delivery is at least once with the in-memory transport: deduplicate on `eventId()` (`sagaId:STATUS`) if acting twice
  would hurt.
- A rejected order is `COMPENSATED`, not `FAILED`; listen for `SagaCompensated` to react to it.

## 7. Resilience4j inside a command handler

**Problem**: a command handler calls a remote service that is sometimes slow or down. You want a timeout, a circuit
breaker or a bulkhead around the call, without retrying for minutes while the saga waits.

**Pattern**: put Resilience4j's annotations on the handler bean's method; keep retrying to Saga Forge. With the
starter and `resilience4j-core` on the classpath, `CallNotPermittedException` (an open breaker) and
`BulkheadFullException` are classified transient, so the transport or the step's `@RetryPolicy` tries again later
instead of compensating at once.

```java
public static class CardGateway {

    private final AtomicInteger calls = new AtomicInteger();

    /** Through a method: a class proxy's own fields are never initialised. */
    public int calls() {
        return calls.get();
    }

    @CircuitBreaker(name = "cards")
    @CommandHandler
    public void charge(ChargeCard command) {
        calls.incrementAndGet();
        DomainEvents.record(new CardCharged(command.invoiceId()));
    }
}
```

Source: `saga-forge-spring-boot-starter/src/test/java/io/github/gkosharovdev/sagaforge/spring/failure/Resilience4jHandlerAdviceTest.java`.

The advice runs once per handling. While the breaker is open, `ChargeCard` is retried by its budget
(`saga-forge.transport.max-attempts`, or the command's own) and the handler body is not called; when the budget is
spent, `BillingSaga` compensates.

Rules:

- Use Resilience4j for what happens inside one call: timeouts (`@TimeLimiter`), breakers, bulkheads, rate limiters.
  Do not use its `@Retry` for long waits: the handler's transaction and, for an in-unit-of-work command, the saga
  instance stay held during every retry. Short in-call retries are fine, but the total number of calls is Resilience4j's
  attempts times the relay's or the step's attempts.
- What Saga Forge's retry does that Resilience4j's cannot: the relay's backoff survives a restart (the message waits in
  the store), the attempt count is recorded on the message and the instance, and when attempts run out the saga
  compensates or a `CommandFailed` event is published.
- Resilience4j's `ignoreExceptions` only keeps an exception out of the breaker's failure rate; it does not make the
  exception final for Saga Forge. Classify business rejections with `saga-forge.failures.final-types` or a marker.
- The handler bean must be proxied by class (CGLIB), Spring Boot's default
  (`spring.aop.proxy-target-class=true`). An interface-based (JDK) proxy of a `@CommandHandler` bean fails startup,
  naming the bean. Read state through methods, not fields: a class proxy's own fields are never initialised.
- Turn the adapter off with `saga-forge.failures.resilience4j.enabled=false`.

### What the handler's transaction holds during a remote call

An outbox command's handler runs inside its unit of work's transaction. Measured against Postgres 16 with Hikari
(`LazyConnectionContainerTest`), while a service handler waits before its first statement:

| Application `DataSource` | Pool connections in use | Backends `idle in transaction` |
|---|---|---|
| Hikari pool | 1 | 0 |
| `LazyConnectionDataSourceProxy` over the pool | 0 | 0 |

The PostgreSQL driver sends `BEGIN` only with the first statement, so a plain pool holds no lock and no snapshot during
the call, but it pins a pool connection for as long as the call lasts. Under many slow calls that can exhaust the pool.
A `LazyConnectionDataSourceProxy` defers taking the connection until the first statement:

```java
@Bean
@Primary
DataSource dataSource(HikariDataSource pool, @Value("${lazy:false}") boolean lazy) {
    return lazy ? new LazyConnectionDataSourceProxy(pool) : pool;
}

@Bean
PlatformTransactionManager transactionManager(DataSource dataSource) {
    return new DataSourceTransactionManager(dataSource);
}
```

Source: `saga-forge-spring-boot-starter/src/test/java/io/github/gkosharovdev/sagaforge/spring/fixtures/lazy/LazyApp.java`.

Make the proxy the application's `DataSource` (the one Saga Forge's storage and the transaction manager use), not a
second bean beside the pool. It helps only a service handler that calls out before touching the database: an aggregate
handler loads its aggregate first, so it holds a connection and an open transaction during the call. Make the remote
call before any database work, or keep the call short with a `@TimeLimiter`.

## 8. A second business key

**Problem**: a booking can be reopened more than once. Each reopen is one change request, and its events (done,
rejected) carry both the booking id and the change request id. Correlating them on the booking id would let a late
rejection of an earlier request compensate the instance of the current one.

**Pattern**: start on the booking id, and associate the instance with its change request in the start step. Steps for
the change request's events correlate on `changeRequestId`, so each request's events reach only its own instance.

```java
@Saga
public static class ReopenSaga {

  @SagaId private String sagaId;
  private SagaContext context;

  @StartSaga
  @SagaStep(associationProperty = "bookingId")
  public void requested(ReopenRequested event) {
    context.associateWith("changeRequestId", event.changeRequestId());
  }

  @EndSaga
  @SagaStep(associationProperty = "changeRequestId")
  public void done(ReopenDone event) {
    // Outcome "done".
  }

  @StartCompensation
  @SagaStep(associationProperty = "changeRequestId")
  public void rejected(ReopenRejected event) {
    // The failure outcome.
  }
}
```

Source: `saga-forge-spring-boot-test/src/test/java/io/github/gkosharovdev/sagaforge/spring/test/app/reopen/ReopenTestApp.java`.

A late rejection of request A, after A completed and while request B runs for the same booking, reaches only A's ended
instance:

```java
@Test
@DisplayName("1: a stale rejection for request A leaves request B's instance alone")
void staleEvent() {
  fixture.given(
      new ReopenRequested("b-1", "A"),
      new ReopenDone("b-1", "A"),
      new ReopenRequested("b-1", "B"));

  Then then = fixture.when(new ReopenRejected("b-1", "A"));

  assertThat(then.result().results().get(0).outcome())
      .isIn(HandlingOutcome.DUPLICATE, HandlingOutcome.UNEXPECTED);
  assertThat(fixture.instance(ReopenSaga.class, "B").status()).isEqualTo(SagaStatus.RUNNING);
  then.expectNoCommands().expectNoOutcomeEvent();
}
```

Source: `saga-forge-test/src/test/java/io/github/gkosharovdev/sagaforge/test/AssociationsFixtureTest.java`.

Rules:

- One value per property: associating another value for a property the instance holds fails the step.
- An association commits with the step's unit of work. When that unit of work fails, the failure write keeps what it
  added, so `SagaFailed.associations()` names the change request for a listener that reports the failure.
- With no instance associated with the value at all, the event is `UNMATCHED`.
- `fixture.instance(ReopenSaga.class, "B")` finds an instance by any of its association values.
