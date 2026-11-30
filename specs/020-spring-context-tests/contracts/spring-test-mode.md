# Contract: the Spring test mode

**Module**: `saga-forge-spring-boot-test` (new) | **Package**: `io.github.gkosharovdev.sagaforge.spring.test` |
**Spec**: FR-001 to FR-016, FR-020, D1 to D3, D5, D6, D9, D10

## Coordinates

```xml
<dependency>
    <groupId>io.github.gkosharovdev</groupId>
    <artifactId>saga-forge-spring-boot-test</artifactId>
    <scope>test</scope>
</dependency>
```

Compile dependencies are `saga-forge-spring-boot-starter`, `saga-forge-test`, `spring-boot-autoconfigure`, `spring-tx`
and `spring-test`. It adds no storage, transport or JDBC dependency.

## Switching it on

```java
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
public @interface AutoConfigureSagaForgeTest {}

public final class SagaForgeTestMode {
  public static final String BEAN_NAME = "sagaForgeTestMode";
  public static ApplicationContextInitializer<ConfigurableApplicationContext> initializer();
  public static SagaFixture fixture(ApplicationContext context);   // IllegalStateException if the mode is off
}
```

| Way in | Usage |
|---|---|
| Annotation | `@SpringBootTest @AutoConfigureSagaForgeTest class OrderTest { @Autowired SagaFixture sagas; ... }` |
| `SpringApplicationBuilder` | `new SpringApplicationBuilder(App.class).initializers(SagaForgeTestMode.initializer()).run(args)` |
| `ApplicationContextRunner` | `.withInitializer(SagaForgeTestMode.initializer()).withConfiguration(AutoConfigurations.of(SagaForgeTestAutoConfiguration.class, ...starter configurations))` |

- No property turns the mode on or off. `saga-forge.enabled=false` still switches all of Saga Forge off, and the test
  mode then backs off with it.
- Applying the initializer twice is harmless.

## What the context contains in test mode

| Bean (type) | Supplied by | Note |
|---|---|---|
| `StorageProvider`, `SagaContextStore` | test mode | In-memory, with the durable value check (FR-010). |
| `EventDispatcher`, `Outbox` | test mode | Transaction-aware views of the loop-back. The outbox is still wrapped by `ApplicationEventPublishingOutbox`. |
| `TransactionBoundary` | test mode | Joins the context's `PlatformTransactionManager`. |
| `PlatformTransactionManager` | application, else test mode | The test mode's manager is `@ConditionalOnMissingBean`. |
| `Clock` | test mode, `@Primary` | `FixtureClock`, starting at `FixtureClock.DEFAULT_START`. |
| `SagaFixture` | test mode | The test view (FR-017). |
| `SagaRuntime`, `CommandGateway`, `EventPublisher`, `SagaOperations` users, host SPIs, vocabularies, event sources, metadata, telemetry, inbound and outbound application-event routes, `sagas` endpoint | starter, unchanged | (FR-006) |
| `MessageStore`, `InMemoryTransport`, `TransportLifecycle`, `sagaforge` endpoint and health, `SchemaInitializer`, Postgres beans | absent | (FR-005) |

## Startup log (FR-016)

The test mode logs one INFO line, through `System.Logger` `io.github.gkosharovdev.sagaforge.spring`, when the runtime
starts:

```
saga.testMode storage=in-memory delivery=synchronous transactions=<application|in-memory> clock=<start instant>
```

## Delivery (FR-012, FR-013)

- **Inside a Spring transaction**: an event dispatched there, and a batch that a unit of work joined to it, are
  delivered after the transaction commits, on the committing thread, before the outermost call returns. On rollback
  they are dropped.
- **Outside a transaction**: an event dispatched there is delivered at once.
- **Bound**: delivery stops after `maxDeliveries` (default 10,000) messages for one call, with
  `IllegalStateException("more than 10000 messages were delivered for one call; last: <type> ...")`.
- **Transactions during delivery**: units of work run during delivery begin a new transaction. They never join the
  transaction that triggered them.
- **Concurrency**: Saga Forge transactions are serialised across threads. A wait of more than 10 seconds fails with
  `IllegalStateException` naming the waiting thread and the holding thread (G-020-05).

## Conflicts (FR-011)

An application bean of type `StorageProvider`, `SagaContextStore`, `EventDispatcher`, `Outbox` or `MessageStore` fails
startup with `SagaForgeConfigurationException`:

> Description: `The Saga Forge test mode supplies the <type>; the application also defines bean '<name>'.`
> Action: `Remove '<name>' from the test context (for example with a profile), or test without @AutoConfigureSagaForgeTest.`

`EventReceiverCustomizer` and `SagaRuntimeCustomizer` beans are allowed. The test mode's own customizer runs last, with
`Ordered.LOWEST_PRECEDENCE`.

## Reset (FR-020)

- **Annotation path**: before every test method, the test mode clears all Saga Forge state, sets the clock back to its
  start and restarts the id counters (`saga-1`, `uow-1`).
- **Programmatic path**: the test calls `sagas.reset()` itself.
- **Contexts**: each context has its own infrastructure.
