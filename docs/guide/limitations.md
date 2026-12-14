# Limitations to design around (0.10.0)

These are known limits of the current release, most important first for a Spring Boot monolith on Postgres and the
in-memory transport. Each has an id in the project's gap register (`.specify/memory/memory.md`), so you can follow its
status in later releases.

| # | Limitation | Design around it |
|---|---|---|
| 1 | **One delivering instance per database** (G-013-01, G-013-02). Several instances share the message store, but only the elected relay delivers: delivery throughput is that of one instance, and a message appended on a standby waits for the leader's next poll (up to `saga-forge.transport.poll-interval`). | Size the delivering instance for the whole message rate; keep handlers short. Spread load with the Kafka transport once it exists. |
| 2 | **An operator cannot retry a failed step** (G-015-01): a `FAILED` saga can only be compensated or marked resolved, since the runtime does not keep the event that triggered the step. Repairs act on one instance at a time (G-015-05) and run its compensations in the calling thread, so a long compensation holds the HTTP call (G-015-04). | Make steps whose failure you would want to retry mark it `TransientFailure` so `@RetryPolicy` retries it; keep compensations short; script bulk repairs over `SagaOperations.list`. |
| 3 | **Retry backoff is in-process** (G-005-01): capped (30 s total by default), and a waiting retry blocks the delivering thread and holds the instance (G-005-02). | Keep retry policies short; for a long wait use a deadline whose timeout step re-arms it, or a scheduled command (see [Deadlines](deadlines.md)). |
| 4 | **Deadlines and scheduled commands do not work with Spring Modulith interop** (G-017-01): the starter keeps Saga Forge's own log for a model with deadlines unless `saga-forge.transport.modulith-interop` is set. A deadline runs up to one poll interval late (G-017-04); overdue ones run in stored, not due, order after downtime (G-017-03). | Leave the interop property unset (or `false`) when a saga declares a deadline. Don't rely on sub-second deadline precision or on the order of two overdue deadlines. |
| 5 | **Two logs are not ordered against each other** (G-014-01): with Saga Forge's own log beside Modulith's registry, an aggregate's events in one log have no order against those in the other. Saga Forge's log orders its events per aggregate on every publishing route. | If you send an aggregate's events on to a broker, send them through one of the two, keyed by the aggregate id, and give consumers an aggregate version to drop stale events. |
| 6 | **An event published inside a host transaction waits for the relay's next poll** (G-014-05), up to `saga-forge.transport.poll-interval`, whether published through Spring or through `EventPublisher`. | Keep the poll interval short where saga start latency matters. |
| 7 | **An abandoned start is only reported by default** (`abandoned-start-policy=report`): a crash between creating an instance and its first unit of work leaves it `CREATED` until its start event is redelivered, which adopts it. The report is deduplicated per process, so each instance logs it again after a restart (G-015-07). | Alert on `saga.recovery.startAbandoned` or the `saga_forge.recovery{kind=start_reported}` counter; choose `fail` when the start event will not come again. |
| 8 | **Schema migrations need Flyway** (G-018-01): `initialize-schema=migrate` runs Saga Forge's versioned migrations with Flyway only; there are no Liquibase changesets. | With Liquibase or DBA-managed DDL, apply `schema.sql` and the upgrade scripts yourself and set `initialize-schema=validate` (see [Database schema](schema.md)). |
| 9 | **Saga metrics need an OpenTelemetry metric exporter** in Spring Boot (G-010-05). | Define an `SdkMeterProvider` bean (see [Operations](operations.md#opentelemetry)). |
| 10 | **A saga step cannot react to another saga's outcome event** (G-011-01): `SagaCompleted`, `SagaFailed` and `SagaCompensated` reach listeners, not sagas. | Listen in the application and publish a domain event, or send a command, that the follow-up saga starts on. |
| 11 | **A failed outbox command always compensates the whole saga**: no step can take the failure and name a business outcome (G-012-03), and a saga that already ended is not changed: a command that fails after its saga `COMPLETED` (G-012-02), or a compensation's command that fails after the saga `COMPENSATED` (G-012-01), only shows as a set-aside message and the warning `saga.command.failure.ignored`. | Send a command whose failure must stop the saga from a step the saga still waits after (it waits for the command's own reply event). Alert on `saga.command.failure.ignored` and on set-aside messages, and make compensation commands idempotent so redelivering one is safe. |

Further constraints of the model:

- **Additional associations** (see [Model reference](model-reference.md#sagacontext-associations)): an association is
  added from a step with `associateWith`, never declared on an annotation (G-025-01); a start whose unit of work never
  committed (an abandoned start) has only its start association (G-025-02); nothing keeps a value unique across
  instances, so two instances associated with one value both continue on its events (G-025-03).

- **Process metadata** (see [Process metadata](metadata.md)): an instance's metadata is fixed when it starts, and a
  step cannot add or change entries (G-019-01); operators can read an instance's metadata but cannot list instances by
  a metadata value (G-019-02); under Spring Modulith interop, listeners that Modulith republishes to run without it
  (G-019-03); an `EventReceiver` decorator must forward `receive(EventDelivery)`, or delivered metadata is lost and the
  thread's is captured instead (G-019-04); metadata is stored and shown in the `sagas` endpoint unredacted, so keep
  secrets and personal data out of it (G-019-06).

- **Failure classification** (see [Failure classification](failure-classification.md)): a hand-assembled host
  passes classifiers to the runtime and the transport separately, so the two can disagree; the starter passes one
  composition to both (G-022-01). `CommandFailed` carries no process metadata, so a command sent without a key can be
  told apart only by its type and id (G-022-02). Spring Framework's own `@Retryable` and `@ConcurrencyLimit` have no
  adapter: their rejections are unclassified unless you list them (G-022-03). An `Outbox` bean that is also another
  Saga Forge SPI than the `EventDispatcher` fails startup (G-022-04). A command budget's `retryOn` is set on the
  annotation only, not by property (G-022-05). The fixture and Spring context tests apply a command's declared
  `retry`, not the `saga-forge.transport.commands[...]` override (G-022-08).

- **Keyed commands** (see [Commands from policies](policies.md)): a key is used only while its message is retained;
  after the retention sweep removed it, the same key stores a new command (G-021-03). A repeat is dropped without
  comparing payloads, so a rerun with a different command under the same key keeps the first (G-021-01). An
  immediate keyed command is deduplicated only within one unit of work; across units of work its handler deduplicates
  on `commandId.value()` (G-021-02). On Postgres, a second sender with the same key waits for the first sender's
  transaction to end (G-021-05). If a policy stores a keyed command first and a saga step later sends the same type
  and key, the step's send is a repeat, so the stored command carries no saga and its failure does not compensate
  that saga (G-021-06).

- **Set-aside messages** (see [Operations](operations.md#redeliver-or-discard-a-set-aside-message)): a saga's
  command set aside before 0.8.0 has no recorded sender reaction and cannot be redelivered, only discarded (G-023-01).
  Only the latest operator action is kept with a message; earlier ones are in the logs (G-023-02). A discarded keyed
  command holds its key until the retention sweep removes it (G-023-03). Under Spring Modulith interop the messages
  live in Modulith's registry and the `sagamessages` endpoint answers 503 (G-023-05). A redelivery made on a standby
  instance waits for the leader's next poll (G-023-06). Messages are redelivered or discarded one at a time
  (G-023-07).

- **Renaming and moving types** (see [Renaming and moving types](renaming.md)): a type has one `name`, there are no
  aliases (G-024-01); renaming a `@SagaStep` method, an association property or a payload field is still a data change
  (G-024-02). An event with a declared name outside the model and the scanned packages is unreadable after a restart
  (G-024-04). A stored payload type that no longer resolves is noticed when its message is set aside, not at startup
  (G-024-06). A new name needs two deploys during a rolling deploy (G-024-10). jMolecules command names are not read
  (G-024-09).

- **jMolecules domains** (see [Vocabularies](vocabularies.md)): an outbox command still needs Saga Forge's
  `@Command(delivery = OUTBOX)` beside jMolecules' `@Command` (G-016-01); a fixture test sees no Spring-published
  events, so a Spring Data aggregate's `@DomainEvents` need an event source registered in the test (G-016-02); a
  plain-typed identifier (`String`, `UUID`) on an event or command is never a link, mark it `@Association` (G-016-05);
  the in-memory transport keys an event linked only by identifier type by that type's name rather than the
  aggregate's, which still orders one aggregate's events together (G-016-06).

- **Spring context tests** (see [Spring context tests](spring-context-tests.md)): delivery is synchronous, so a context
  test never sees poll latency, leasing, per-aggregate ordering under concurrency or redelivery after a crash
  (G-020-01); a rollback restores Saga Forge's state but not your own test doubles (G-020-02); Saga Forge transactions
  run one at a time, and a wait over 10 seconds fails (G-020-05); a `Clock` injected by name or qualifier does not
  follow the test clock (G-020-07); `@Async` and `@ApplicationModuleListener` listeners run on your executor, so the
  call returns before them unless the test defines a `SyncTaskExecutor` named `applicationTaskExecutor` (G-020-08).

- **`SagaContext` values must be JSON scalars on Postgres** (`String`, `Boolean`, `Integer`, `Long`, finite `Double`,
  `List`, `Map` with `String` keys). Store `BigDecimal` as a string; a small `Long` reads back as `Integer` (G-003-07).
- **`SagaContext` values survive rollbacks and retries**: write them so that writing again is harmless.
- **Outside effects are not rolled back**: any handler that calls an outside system takes a `CommandId` parameter and
  passes `commandId.value()` on as the idempotency key (G-005-03). The triggering request itself is not deduplicated
  before a saga exists (G-005-04).
- **Compensation**: no wait for an undo's confirmation event (G-006-02); a stalled `COMPENSATING` instance resumes only
  through a recovery sweep after `saga-forge.recovery.stall-age`; a compensation sees the trigger's event type, not the event (G-006-06) — keep what it needs
  in `SagaContext`; a failed compensation is not retried on its own (G-006-09), only by an operator's resume, after which the instance keeps only the latest round's failure and earlier ones live in the history (G-015-03); compensations can run again after a crash, so
  their commands must be idempotent.
- **An unmarked exception ends the saga `FAILED` without compensation**; mark exceptions `TransientFailure` or
  `FinalFailure` (or list them in `retryOn`) when the difference matters.
- **An outbox command's failure is retried with the transport's backoff**, not the sending step's `@RetryPolicy`; an
  unmarked exception there is retried up to `saga-forge.transport.max-attempts` and then compensates the saga.
- **Publishing**: an application that publishes the same event both through Spring's `ApplicationEventPublisher` and
  through `EventPublisher` has it stored twice; keep one call. `saga-forge.application-events.mode=after-delivery` is
  deprecated and refused while the inbound route (`saga-forge.application-events.inbound.enabled`) is on. A
  hand-assembled runtime with the default `ImmediateDispatchOutbox` reports `DUPLICATE` for its own instance when a
  recorded event fans out to another saga type (G-014-04); so does any `EventReceiver` decorator that does not
  forward `receive(event, sourceSagaId)`.
- **Deadlines**: a deadline the relay already leased when it was cancelled is still delivered, then ignored
  (G-017-05); a scheduled command is not cancelled when its saga ends, so cancel it in the ending step if it must not
  run (G-017-06).
- **Operations**: every application instance runs recovery sweeps, each repair guarded by the instance's lock, not
  by leadership (G-015-02); an instance listing is read page by page, not as one snapshot, so an instance that changes
  between two pages may appear on both or neither (G-015-06).
- **Delivery order is per aggregate, not per saga instance** (G-007-04); the transport is at least once.
- **Not available**: Kafka transport, MySQL and MongoDB storage, a Quarkus extension, programmatic abort, Spring test
  slices for the fixture (G-009-01).
