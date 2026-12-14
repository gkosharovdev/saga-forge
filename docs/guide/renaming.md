# Renaming and moving types

Saga Forge stores the type of every saga instance and every message it keeps, and it hashes a command's type into the
command's identity. By default that type is the fully qualified Java class name, so an ordinary refactoring, such as
moving a command into another package, changes what Saga Forge computes for it after the deploy. A stable `name`
decouples the stored type from the class.

## What Saga Forge stores by type

| Stored value | Where | Comes from |
|---|---|---|
| Saga type | `saga_instance.saga_type`, `saga_message_store.source_saga_type`, `DeadlineReached.sagaType`, `SagaCompleted`/`SagaFailed`/`SagaCompensated.sagaType`, the `sagas` endpoint's filters | `@Saga(name)`, else the class name |
| Payload type of a message | `saga_message_store.payload_type` (how a stored message is read back), `MessageListing.payloadType`, the `sagamessages` endpoint | `@Command(name)` or `@DomainEvent(name)`, else the class name |
| Command identity | the value of `CommandId.keyed`, `ScheduledCommandId.of` and a step's `CommandId` (hashed), so the message id of a keyed or scheduled command; `CommandId.commandType` in `saga_message_store.command_id`, `CommandFailed`, `CompensationTrigger.commandType`, `OutcomeTrigger.commandType` | `@Command(name)`, else the class name |
| Triggering event of a compensation | `CompensationTrigger.eventType` | `@DomainEvent(name)`, else the class name |
| Ordering key | `saga_message_store.ordering_key`: the command's type, or the aggregate (or identifier) class of an event, then the id | as above for commands; aggregate class names for events |
| Exception types | `failure_cause_type`, `failure_causes`, `last_failure` | the exception's class name |
| Step names | `saga_instance.steps`, `saga_lifecycle_history.step_name`, outcomes, `@SagaCompensation(forStep)`, a step's `CommandId` (hashed) | the `@SagaStep` method's name |
| Compensation method names | the `CommandId` of every command a compensation sends (hashed, so `saga_message_store.command_id` and the key a handler passes on), and how the runtime finds the sender of a failed outbox command | the `@SagaCompensation` method's name |
| Association properties, deadline names, `SagaContext` keys, payload fields | `saga_association`, `open_deadlines`, `saga_context`, the payload JSON | your own strings and field names |

Framework types (`DeadlineReached`, `CommandFailed`, the outcome events) keep their class names; they do not move.

A compensation is recorded under the step it undoes: instances and history name the step, never the compensation
method, and `Then.expectCompensations` takes method names. The method's name is still stored through the identity of
the commands it sends (see below).

An outcome listener should compare `sagaType()` with `TypeNames.ofSaga(YourSaga.class)`, not with the class name, so it
keeps matching after the saga moves under its old name.

## Renaming or moving a message type

### Safe as is

- Moving or renaming a command, event or saga class that already declares a `name`.
- Moving or renaming classes Saga Forge stores nothing about: aggregates (but see ordering keys below), handler hosts,
  services, policies, listeners.
- Moving or renaming an exception class. Stored failures keep showing the old name; update
  `saga-forge.failures.final-types` and `transient-types` if they list it.
- Moving an aggregate class: only the ordering keys of events already waiting in the message store change, so those
  events and the ones recorded after the deploy are not ordered against each other. Messages recorded after the deploy
  are ordered as before.

### Needs `name`

Moving or renaming a command, an event or a saga class. Give the moved class its old fully qualified class name as its
`name`, in the same change that moves it:

```java
// saga-forge-storage-postgres/src/test/java/io/github/gkosharovdev/sagaforge/storage/postgres/MovedCommandPostgresContainerTest.java
/** The command as released before the move. */
@Command(delivery = CommandDelivery.OUTBOX)
record ExpireUnpaidBooking(String bookingId) {}

/** The same command after the move, named after the old class. */
@Command(
    delivery = CommandDelivery.OUTBOX,
    name =
        "io.github.gkosharovdev.sagaforge.storage.postgres.MovedCommandPostgresContainerTest$ExpireUnpaidBooking")
record MovedExpireUnpaidBooking(String bookingId) {}
```

With it, everything stored before the deploy keeps matching:

- `ScheduledCommandId.of(MovedExpireUnpaidBooking.class, key)` is the handle the old class scheduled under, so
  `cancel` and `reschedule` find the pending deadline;
- a keyed re-send of the moved class is deduplicated against the old class's message;
- stored messages of the old class are read as the moved class;
- a saga moved with `@Saga(name = "<old class name>")` finds and continues the instances started before the move.

```java
// saga-forge-runtime/src/test/java/io/github/gkosharovdev/sagaforge/runtime/StableSagaNameTest.java
@Saga(name = "io.github.gkosharovdev.sagaforge.runtime.StableSagaNameTest$BookingSaga")
static class MovedBookingSaga {
```

Delete the old class in the same change: two types that answer to one name fail startup (R36). A type that declares a
name also answers to its own class name, so a class that starts declaring a name, without moving, still reads the
messages stored under its class name.

A logical name such as `booking.expire-unpaid` works the same way. Choose it when you first introduce the type, or set
the old class name now and keep it: changing a name later is a data change (below).

### Needs a migration

- **Changing a declared name, or giving an existing type a name other than its class name.**
  - Events: messages already stored keep the old payload type. Unless the old payload type is the type's own current
    class name, rewrite the waiting and set-aside rows before the deploy:
    `UPDATE saga_message_store SET payload_type = '<new>' WHERE payload_type = '<old>' AND status IN ('UNCONSUMED', 'SET_ASIDE')`.
  - Commands: the name is hashed into the command's identity, which SQL cannot recompute (the key parts are not
    stored). A scheduled or keyed command stored before the change can no longer be cancelled, rescheduled or
    deduplicated through `ScheduledCommandId.of` or the key, and a step retried after the deploy sends its command under
    a new `CommandId`. Change a command's name only when no keyed or scheduled command of the type is waiting, and when
    its handlers do not rely on the `CommandId` across the deploy; rewrite `payload_type` as for events.
  - Sagas: rewrite `saga_instance.saga_type`, `saga_message_store.source_saga_type` and the `sagaType` inside waiting
    deadlines (`payload ->> 'sagaType'` of rows whose `payload_type` is
    `io.github.gkosharovdev.sagaforge.core.deadline.DeadlineReached`).
- **Renaming a `@SagaStep` method** of a saga with running instances: the step name is stored with each instance and
  hashed into the step's `CommandId`s. Keep step method names, or let the running instances end first.
- **Renaming a `@SagaCompensation` method** while an instance is `COMPENSATING` or `COMPENSATION_FAILED`, or while an
  outbox command the compensation sent is waiting or set aside: a compensation that runs again after the deploy (a
  resume, a recovery sweep) sends its commands under a new `CommandId`, so a handler that passes the id on as an
  idempotency key sees a new key; and a failure reported for a command sent under the old name finds no sender and is
  ignored, so the instance is not marked `COMPENSATION_FAILED`. With no compensation in flight, renaming it is safe.
- **Renaming an association property or a payload field**: stored associations and payloads keep the old name. A
  payload field missing from a stored message is read as `null`. This holds for a property a step adds with
  `SagaContext.associateWith` as for the start property: keep the name an instance was stored with while instances
  with it are running.

### Changing the event a step takes

The runtime routes an event by its exact class to the steps that take it, and stores the step by its method name, not
by its event type. Changing a step's parameter type, while keeping the method name, therefore:

- leaves running instances alone: their completed steps keep matching by name. A start step runs once per instance,
  so a new start event type matters only for new instances; one for an association that already has an active
  instance is a `DUPLICATE_START`, as before.
- drops events of the old type that are delivered after the deploy. Such an event is still read if its class exists:
  no step takes it, so it is logged as `saga.event.ignored` and marked consumed, without an error. If its class was
  deleted, the message cannot be read and is set aside as `UNREADABLE` (see the `sagamessages` endpoint). A start
  instance left `CREATED` by a crash is adopted only by a redelivery of its start event, so an old-type start event
  cannot adopt it: the recovery sweep reports it as an abandoned start, or fails it under `AbandonedStartPolicy.FAIL`.

Before such a deploy, check that no message of the old event type waits in the message store:
`SELECT count(*) FROM saga_message_store WHERE payload_type = '<old event type>' AND status IN ('UNCONSUMED', 'SET_ASIDE')`.

### During a rolling deploy

An older release cannot read a message stored under a name only the newer release declares. Setting `name` to the old
class name avoids this: both releases store and read the same payload type. A new logical name can be introduced safely
in two steps: first deploy the type with its new `name`, then deploy the senders.

## jMolecules events

A jMolecules `@DomainEvent(namespace = "booking", name = "paid")` names the event `booking.paid` once you set
`saga-forge.jmolecules.event-names=true` (off by default, because an event that declares a jMolecules name would
otherwise be stored under that name after the upgrade). A Saga Forge `@DomainEvent(name)` on the same type must agree
(R30). Commands are named only by Saga Forge's `@Command(name)`; a jMolecules `@Command(name)` is not read, since
`CommandId.keyed` computes the name without knowing the enabled vocabularies.

## Hosts that assemble Saga Forge themselves

The starter registers one `MessageTypes` bean (the model's commands and events, plus every named command and event in
the scanned packages) and hands it to its message store. A hand-assembled `PostgresMessageStore` needs it too:
`new PostgresMessageStore(dataSource, transactions, classLoader, MessageTypes.of(domainTypes, modelClasses))`. Without
it, a message stored under a declared name cannot be read and is set aside.

Spring Modulith's own `event_publication.event_type` and `listener_id` columns, for events your application publishes
to its own listeners, belong to Spring Modulith; Saga Forge's messages inside the registry carry the stable name.
