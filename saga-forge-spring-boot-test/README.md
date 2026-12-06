# saga-forge-spring-boot-test

Spring context tests without a database. With this module in test scope, a test switches Saga Forge into its **test
mode**: the starter assembles the runtime from the application's own beans as in production, but Saga Forge's storage,
context store and transport are in memory, delivery is synchronous, and time is a test clock. A call into the
application returns only after every saga it started or advanced has done its work, so a test asserts straight after
it, with no polling and no database.

The application's own repositories stay the application's: replace them in the test (a Spring Data map repository, an
in-memory class), or exclude their auto-configuration. The test mode replaces Saga Forge's parts only.

```xml
<dependency>
    <groupId>io.github.gkosharovdev</groupId>
    <artifactId>saga-forge-spring-boot-test</artifactId>
    <version>${saga-forge.version}</version>
    <scope>test</scope>
</dependency>
```

The module first ships in the release after 0.5.0. It depends on `saga-forge-spring-boot-starter`, `saga-forge-test`,
`spring-boot-autoconfigure`, `spring-tx` and `spring-test`, and adds no storage, transport or JDBC dependency.

## Switching it on

No property switches the test mode on. Use one of:

| Way in | How |
|---|---|
| `@SpringBootTest` | annotate the test class `@AutoConfigureSagaForgeTest` and inject `SagaFixture` |
| `SpringApplicationBuilder` | `.initializers(SagaForgeTestMode.initializer())`, then `SagaForgeTestMode.fixture(context)` |
| `ApplicationContextRunner` | `.withInitializer(SagaForgeTestMode.initializer())` plus `SagaForgeTestAutoConfiguration` and the starter's configurations |

`saga-forge.enabled=false` still switches Saga Forge off; the test mode backs off with it.

## What is replaced

| Part | In test mode |
|---|---|
| `StorageProvider`, `SagaContextStore` | in memory, with the durable `SagaContext` value check (a `BigDecimal` fails the step that stored it) |
| `EventDispatcher`, `Outbox` | the fixture's loop-back, delivering after the Spring transaction commits |
| `TransactionBoundary` | joins the context's `PlatformTransactionManager`; an in-memory one is added only when the application has none |
| `Clock` | a `@Primary` `FixtureClock`, starting at `FixtureClock.DEFAULT_START` |
| `SagaFixture` | a bean: expectations over the running context |
| `MessageOperations` | the fixture's `messages()`, so the `sagamessages` endpoint lists, redelivers and discards given-up commands |
| `MessageStore`, `InMemoryTransport`, Postgres storage, `SchemaInitializer`, the `sagaforge` endpoint | absent |

Everything else is the starter's, unchanged: model collection and validation, the host SPIs over Spring beans, the
inbound and outbound application-event routes, vocabularies, event sources, metadata, telemetry and the `sagas`
endpoint. Startup failures (an invalid model, a handler without a bean, an invalid property) read exactly as in
production. The startup log shows one line: `saga.testMode storage=in-memory delivery=synchronous ...`.

## Delivery and transactions

- An event published or a command sent inside a Spring transaction is delivered after that transaction commits, on
  the committing thread, before the outermost call returns. A rollback drops it, and Saga Forge's state written in
  that transaction is restored.
- Outside a transaction, delivery happens at once.
- Units of work during delivery run in their own transactions; they never join the caller's.
- A call that keeps producing messages stops after 10,000 deliveries with an `IllegalStateException` naming the last
  one.
- A failing outbox command is redelivered at once, up to `saga-forge.transport.max-attempts`, with no backoff wait; a
  command type's own `@Command(retry = @RetryPolicy(...))` budget applies, its waits advancing the clock. Per-type
  `saga-forge.transport.commands[...]` overrides are not applied in test mode.
- Failures are classified as in production: by the context's `FailureClassifier` beans and
  `saga-forge.failures.final-types`/`transient-types`, then the markers.
- Saga Forge transactions are serialised across threads; a wait of more than 10 seconds fails, naming both threads.

## Time

`sagas.whenTimeElapses(...)` and `whenTimeReaches(...)` move the clock and deliver what came due: deadlines and
scheduled commands. A retry wait advances the clock instead of sleeping. `sagas.clock().advance(...)` only moves the
clock. Application code that injects the primary `Clock` follows it too.

## Expectations

`sagas.whenInvoking(() -> service.call(...))` runs the call and returns the usual `Then`; `sagas.instance(type,
associationValue)` reads one instance (it fails when several match); `sagas.operations()` gives `SagaOperations`.
`expectCommandSetAside(type, classification)` sees an outbox command sent outside a saga that was given up for good;
`expectCommandFailed(type[, classification])` and `expectNoCommandFailed()` see the `CommandFailed` event it is
announced with, which the application's `@EventListener`s also receive (`saga-forge.command-failed-events.enabled`).
`aggregate(...)` and `givenAggregates(...)` are not available: the application's repositories hold its aggregates.

## Reset

With the annotation, every test method starts from empty Saga Forge state, the clock at its start and ids at `saga-1`.
With the programmatic switch, call `sagas.reset()` yourself. The application's own doubles are not reset or rolled
back, and since saga and command ids start again, a stand-in keyed by them sees the same keys again after a reset.

## Conflicts

An application bean of type `StorageProvider`, `SagaContextStore`, `EventDispatcher`, `Outbox` or `MessageStore` fails
test-mode startup: remove it from the test context (for example with a profile), or test without the test mode.
`EventReceiverCustomizer` and `SagaRuntimeCustomizer` beans are allowed.

## Limits

- Synchronous delivery hides poll latency, leasing, per-aggregate ordering under concurrency and redelivery after a
  crash. Keep a container test for those.
- `@Async` listeners, Spring Modulith's `@ApplicationModuleListener` among them, run on the application's executor:
  define a `SyncTaskExecutor` named `applicationTaskExecutor` in the test, or await them.
- A `Clock` injected by name or qualifier, not the primary one, does not follow the test clock.
- Concurrency in a context test differs from Postgres: Saga Forge transactions run one at a time.

The user guide's [Spring context tests](../docs/guide/spring-context-tests.md) page walks through an example.
