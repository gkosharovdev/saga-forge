# Sending commands from a policy

A **policy** in the application, outside any saga, reacts to an event by sending a command: "when an order completes,
mail its receipt". Such a policy usually runs as an at-least-once listener (Spring Modulith's
`@ApplicationModuleListener`, or a `@TransactionalEventListener` in a transaction of its own). It can run again for
the same event: after a crash, a timeout, or a republication of an incomplete event.

Inside a saga, a step's command already has a stable identity. Outside a saga, a plain `send` gets a new identity on
every call, so each rerun of the listener stores another command. Pass an **idempotency key** instead, and the command
is stored and handled once, however often the policy runs.

## Send and schedule with a key

```java
@TransactionalEventListener
@Transactional(propagation = Propagation.REQUIRES_NEW)
public void on(OrderCompletedEvent event) {
  String orderId = event.orderId();
  commands.send(new SendReceiptCommand(orderId), IdempotencyKey.of("receipt", orderId));
  commands.schedule(
      new RequestReviewCommand(orderId),
      clock.instant().plus(REVIEW_DELAY),
      IdempotencyKey.of("review", orderId));
}
```

Source: `saga-forge-example-spring/src/main/java/io/github/gkosharovdev/sagaforge/example/spring/ReceiptPolicy.java`

Both commands are `@Command(delivery = CommandDelivery.OUTBOX)` types. The handler has no deduplication of its own (the
`receiptFailures` queue lets the example's tests make a mail fail, see [Failure classification](failure-classification.md)):

```java
@CommandHandler
public void handle(SendReceiptCommand command) {
  RuntimeException failure = receiptFailures.poll();
  if (failure != null) {
    throw failure;
  }
  receipts.add(command.orderId());
}
```

Source: `saga-forge-example-spring/src/main/java/io/github/gkosharovdev/sagaforge/example/spring/CustomerNotifications.java`

What happens on a rerun:

- **`send(command, key)`** of an outbox command stores the message with an id computed from the command's type and
  the key. If the message store still holds a message with that id, waiting, handled or set aside, nothing is stored
  and `send` returns normally. The repeat is logged at INFO as
  `saga.command.duplicate commandType=… commandId=…` and counted in `saga_forge.command.duplicates`.
- **`schedule(command, at, key)`** does the same for a scheduled command and returns the same `ScheduledCommandId`
  every time. The first due time and payload stand; a rerun does not move it.
- Two senders racing with the same key end with one stored message, and neither fails.
- The handler sees the same `CommandId` on every delivery and redelivery: `commandId.value()` is the same value
  whoever sent the command. A handler that passes it on to an outside system as the idempotency key therefore has
  one idempotency path for saga-sent and policy-sent commands.

## Choosing a key

The key is one or more non-blank strings (`IdempotencyKey.of("receipt", orderId)`, at most 16 parts of at most 1,024
characters). Make it name the **business intent**, not the delivery: the order id for "one receipt per order", the
booking id and the date for "one reminder per booking per day". The command type is part of the identity, so the same
key used with two command types gives two commands.

Don't use a random value or a timestamp of the delivery: the rerun would compute a different key.

## Move or withdraw a scheduled command by key

You don't need to keep the returned handle: `ScheduledCommandId.of(RequestReviewCommand.class, key)` computes it, and
`CommandGateway.reschedule(handle, newTime)` and `CommandGateway.cancel(handle)` take it.

`reschedule` moves a command that is still waiting and has not been attempted yet; it returns `false` if the command
is being delivered, was handled, cancelled or set aside, or is unknown. A time in the past makes it due at once.
`reschedule` also works for handles an unkeyed `schedule` returned.

A cancelled command was never handled, so its key is free again: a later `schedule` (or `send`) with the same key
stores the command anew, under the same handle, and it runs once. This also holds when the cancel and the new
`schedule` happen in one transaction. Neither works under Spring Modulith interop, which
stores no due times (see [Deadlines](deadlines.md)).

## How long a key stays used

A key stays used while its message is retained in the message store: until the retention sweep removes the consumed
message, 7 days after it was handled by default (`saga-forge.transport.retention`). After that, the same key stores
a new command. If a policy can rerun later than that, lengthen the retention or keep your own record of handled keys.

A key is a deduplication window, not a once-ever guarantee. Some reruns have no upper bound: Spring Modulith
republishes an incomplete event publication until its listener succeeds, so an outage or a listener that fails until
a fix is deployed can run the policy again weeks later. No retention covers that. When repeating a command's effect
would be wrong, its handler still needs its own check against the business state, for example "a reminder was
already sent for this due date".

## Immediate commands

A command without `delivery = OUTBOX` runs in the sender's unit of work and stores no message. Sent with a key, its
handler gets the key's `CommandId`, and a repeat in the same unit of work is skipped. In separate units of work the
handler runs each time with the same `commandId.value()`, so the handler (or the outside system it calls) deduplicates
on it.

## From a saga step

A keyed send from a saga step keeps the saga scope: a failure of the command for good still compensates the saga, as
for an unkeyed outbox command. Without a key, a step's commands already have stable identities; use a key in a step
only when the same command may also be sent from elsewhere and must be stored once.

## Testing it

`SagaFixture` and the Spring context test mode keep a key used until `reset()`. A context test can call the policy
again to stand in for a redelivery:

```java
policy.on(new OrderCompletedEvent("order-11"));
policy.on(new OrderCompletedEvent("order-11"));

assertThat(notifications.receipts()).containsExactly("order-11");
assertThat(notifications.reviewRequests()).isEmpty();
sagas.whenTimeElapses(ReceiptPolicy.REVIEW_DELAY.plus(Duration.ofMinutes(1)));
assertThat(notifications.reviewRequests()).containsExactly("order-11");
```

Source: `saga-forge-example-spring/src/test/java/io/github/gkosharovdev/sagaforge/example/spring/KeyedPolicyContextTest.java`

Calling the bean works only when the listener runs on the caller's thread. Spring Modulith's
`@ApplicationModuleListener` is `@Async`: calling the bean runs each call on another thread, and `whenTimeElapses`
then races them, so the test passes or fails by timing. Call the bean's target object instead, in a transaction of
its own, as the listener would run:

```java
OrderCompletedEvent completed = new OrderCompletedEvent("order-12");
inTransaction(() -> policy().on(completed));
inTransaction(() -> policy().on(completed));

assertThat(notifications.receipts()).containsExactly("order-12");
sagas.whenTimeElapses(ReceiptPolicy.REVIEW_DELAY.plus(Duration.ofMinutes(1)));
assertThat(notifications.reviewRequests()).containsExactly("order-12");
```

with

```java
private static void inTransaction(Runnable work) {
  new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
      .executeWithoutResult(status -> work.run());
}

private static ReceiptPolicy policy() {
  return AopTestUtils.getUltimateTargetObject(context.getBean(ReceiptPolicy.class));
}
```

Source: `saga-forge-example-spring/src/test/java/io/github/gkosharovdev/sagaforge/example/spring/KeyedPolicyOwnTransactionContextTest.java`

The same applies to any `@Async` listener. To run such listeners on the test thread instead, see [Asynchronous listeners](spring-context-tests.md#asynchronous-listeners).
