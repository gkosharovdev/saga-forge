# Saga Forge Spring Boot starter

The starter turns a Spring Boot application into a Saga Forge host with no assembly code. Add it with a storage module
and a `DataSource`, and a started `SagaRuntime` is in the context. The starter collects the sagas, handlers and
aggregates of the application, builds the runtime over the application's database and transactions, and starts it
before any message is delivered.

Requires Java 21 and Spring Boot 4.1.

## What you get by default

| Piece | Assembled from | Replace it with a bean of type |
|---|---|---|
| `SagaRuntime`: built, validated, started | everything below | `SagaRuntime` |
| Saga model | `@Saga`, `@Aggregate` and handler/loader/saver classes in the application's packages (those of `@SpringBootApplication`), beans of such classes, `saga-forge.scan-packages`, `SagaModelContributor` beans | add a `SagaModelContributor` |
| `CommandGateway`, `EventPublisher` beans | the runtime | `CommandGateway`, `EventPublisher` |
| Saga storage and `SagaContext` values | `saga-forge-storage-postgres` over the application's `DataSource` | `StorageProvider`, `SagaContextStore` |
| Transactions | the application's `PlatformTransactionManager`; a saga's unit of work joins the surrounding transaction | `TransactionBoundary` |
| Transport | the in-memory transport over a durable message store in the same database (survives restarts, at least once, per-aggregate order) | `InMemoryTransport`, `MessageStore` |
| Saga objects | a prototype-scoped bean of the saga class when there is one (constructor injection works), otherwise its no-argument constructor | `SagaObjectProvider` |
| Command handler, loader and saver hosts | their beans | `HandlerInstanceProvider` |
| Extra handler parameters | resolved from the context like an injection point (`@Qualifier` honoured) | `HandlerParameterResolver` |
| Aggregates without `@AggregateLoader`/`@AggregateSaver` | their Spring Data repository (`findById`/`save`) | `AggregateResolver` |
| Domain events as Spring application events | every recorded event, and every `EventPublisher` publication, published inside its transaction (`application-events.mode=in-transaction`) | set `saga-forge.application-events.mode` |
| Spring events to sagas | an event published through `ApplicationEventPublisher` whose type a saga has a step for is stored for sagas in the publishing transaction | `saga-forge.application-events.inbound.enabled=false` |
| Vocabularies of domain markers | Saga Forge's annotations, plus jMolecules' markers when `saga-forge-jmolecules` is on the class path; every `DomainTypeResolver` bean adds one | `DomainTypes`; `saga-forge.jmolecules.enabled=false` |
| Message types by stable name | one `MessageTypes` bean: the model's commands and events, plus every command and event in the scanned packages that declares a name; the Postgres and Spring Modulith message stores read payload types through it. Two types with one name fail startup | `MessageTypes` |
| Aggregate event sources | every `AggregateEventSource` bean, asked in `@Order` order after each aggregate command handler; none by default (Spring Data `@DomainEvents` reach sagas through the inbound route) | — (define or omit the beans) |
| Lifecycle | the runtime starts after the context refreshed, then the transport; on shutdown the transport stops first | — |
| Spring Modulith | with its event publication registry present, the transport stores its messages there: one outbox | `saga-forge.transport.modulith-interop=false` |
| Actuator | with Actuator present, a read-only `sagaforge` endpoint (counts, leadership, `vocabularies`, `eventSources`, `metadata`) and a `sagaforge` health indicator (`ATTENTION` while messages are set aside, `DEGRADED` while no relay leads; neither changes the overall health by default) | Spring Boot's `management.*` properties |
| OpenTelemetry | the application's `OpenTelemetry` bean (Spring Boot's OpenTelemetry setup, or Micrometer Tracing's OpenTelemetry bridge) handed to the runtime and the transport: saga spans inside the request's trace, saga metrics, trace context stored with every message | `SagaForgeTelemetry`, or `saga-forge.telemetry.*` |

Every bean backs off when the application defines one of the same type. Two `SagaRuntime` beans fail startup.

## Common setups

### Spring Boot, Postgres and the in-memory transport (baseline)

```xml
<dependency>
    <groupId>io.github.gkosharovdev</groupId>
    <artifactId>saga-forge-spring-boot-starter</artifactId>
    <version>0.10.0</version>
</dependency>
<dependency>
    <groupId>io.github.gkosharovdev</groupId>
    <artifactId>saga-forge-storage-postgres</artifactId>
    <version>0.10.0</version>
</dependency>
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-data-jdbc</artifactId>  <!-- or spring-boot-starter-jdbc -->
</dependency>
```

```properties
spring.datasource.url=jdbc:postgresql://localhost:5432/orders
spring.datasource.username=orders
spring.datasource.password=orders
# production: apply Saga Forge's versioned migrations with Flyway (or `always` in development)
saga-forge.storage.postgres.initialize-schema=migrate
```

`migrate` needs `org.flywaydb:flyway-core` and `org.flywaydb:flyway-database-postgresql` (versions from Spring Boot).
Saga Forge applies its migrations after your own Flyway migrations, under its own history table
`saga_forge_schema_history`, and takes over a database created earlier from `schema.sql` at its version. See the
guide's [Database schema](../docs/guide/schema.md) page.

Publish the event that starts a saga the usual Spring way, through `ApplicationEventPublisher` (or from a Spring Data
aggregate's `@DomainEvents`). Inside a `@Transactional` method, the event is stored with your own changes and delivered
to the saga after the commit; Spring listeners receive the same publication:

```java
@Service
class OrderPlacement {
    private final OrderRepository orders;
    private final ApplicationEventPublisher events;

    OrderPlacement(OrderRepository orders, ApplicationEventPublisher events) {
        this.orders = orders;
        this.events = events;
    }

    @Transactional
    void place(String orderId, BigDecimal amount) {
        orders.save(Order.create(orderId));
        events.publishEvent(new OrderCreatedEvent(orderId, amount));
    }
}
```

The complete application is `saga-forge-example-spring`.

### Publishing events: one publication, every consumer

An event reaches every saga step and every Spring listener that wants it once, whichever way it was published:

| Published by | Sagas | Spring listeners (`@ApplicationModuleListener`, `@TransactionalEventListener`, `@EventListener`) |
|---|---|---|
| `ApplicationEventPublisher.publishEvent`, or a Spring Data aggregate's `@DomainEvents`, outside a saga | stored in the publishing transaction, delivered after commit | Spring delivers it |
| the same, inside a saga step or command handler | recorded in that unit of work, like `DomainEvents.record` | Spring delivers it; Saga Forge does not publish it again |
| `DomainEvents.record` in a step or handler | the unit of work | published inside the unit of work's transaction |
| Saga Forge's `EventPublisher` | stored in the caller's transaction | published in the same transaction |

Only events whose type a saga has a step for are stored for sagas; others pass by untouched. Switch the Spring route off
with `saga-forge.application-events.inbound.enabled=false`.

**Upgrading:** an application that published the same event both through Spring and through `EventPublisher` now has
it stored twice. Keep one of the two calls (Spring's, preferably).

### With Spring Modulith

Add Spring Modulith's JDBC event publication registry. Nothing else changes:

```xml
<dependency>
    <groupId>org.springframework.modulith</groupId>
    <artifactId>spring-modulith-starter-jdbc</artifactId>
</dependency>
```

```properties
spring.modulith.events.jdbc.schema-initialization.enabled=true
```

The transport now keeps its messages in Modulith's registry, so the application has one outbox. A saga's domain events
reach other modules' `@ApplicationModuleListener`s with Modulith's guarantees: after the commit, in the listener's own
transaction, never after a rollback, and resubmittable through `IncompleteEventPublications` when the listener failed.

```java
@Component
class PaymentNotifier {
    @ApplicationModuleListener
    void on(PaymentProcessedEvent event) { ... }
}
```

`ApplicationModules.of(App.class).verify()` keeps passing: the starter adds no type to your modules.

Modulith's registry cannot hold a message until a due time. So when the model declares saga deadlines
(`@StartDeadline`) and `saga-forge.transport.modulith-interop` is not set, the transport keeps Saga Forge's own message
log beside Modulith's registry and logs `saga.transport.modulithInterop.skipped`. Module listeners still receive saga
events with Modulith's guarantees: both logs are written in the same transaction. An explicit
`saga-forge.transport.modulith-interop=true` with deadlines refuses to start, and the failure analysis says so.

With two logs, nothing orders an event in one against an event in the other. If you send an aggregate's events on to
a broker, send them through one of the two, keyed by the aggregate id.

### With saga deadlines

Deadlines need nothing beyond the baseline setup: the transport's outbox over the Postgres message store schedules and
cancels them. Two things come from the application context:

- **`${...}` durations** are resolved through Spring's `Environment`, so a deadline's length is an ordinary property:

  ```java
  @StartDeadline(name = "courierAssignment", duration = "${checkout.courier-assignment:PT2H}",
          cancelledBy = "onShipmentDispatched")
  ```

  ```properties
  checkout.courier-assignment=PT90M
  ```

  A property that is unset with no default, or that holds no ISO-8601 duration, fails startup naming the saga, the
  deadline and the key.
- **One clock.** A `java.time.Clock` bean is used by the runtime (when a deadline is due) and by the transport (when a
  message is delivered). Without one, both use the UTC system clock.

A due deadline is delivered on the transport's next poll, so it can run up to `saga-forge.transport.poll-interval`
late.

### With OpenTelemetry

Nothing to add when the application already traces with OpenTelemetry: the starter passes the application's
`OpenTelemetry` bean to the runtime and the transport. Either setup provides one:

```xml
<!-- Spring Boot's OpenTelemetry setup -->
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-opentelemetry</artifactId>
</dependency>
<!-- or Micrometer Tracing with its OpenTelemetry bridge -->
<dependency>
    <groupId>io.micrometer</groupId>
    <artifactId>micrometer-tracing-bridge-otel</artifactId>
</dependency>
```

Each saga unit of work, step and command becomes a span in the trace of the request that published the start event,
also when the message store delivers an event later or after a restart. Spans carry no association values, contents
or failure messages unless switched on below. The span and metric names are in the guide's telemetry
reference (`docs/guide/operations.md`).

**Metrics** are recorded through OpenTelemetry's metrics API. Spring Boot exports them only when the application
defines an `SdkMeterProvider` bean with an exporter (Spring Boot itself sends its own metrics through Micrometer); for
example, with `opentelemetry-exporter-otlp`:

```java
@Bean
SdkMeterProvider sdkMeterProvider(Resource resource) {
    return SdkMeterProvider.builder().setResource(resource)
            .registerMetricReader(PeriodicMetricReader.builder(OtlpHttpMetricExporter.getDefault()).build())
            .build();
}
```

Without it, saga spans are exported and saga metrics are dropped (memory.md G-010-05).

### With Actuator

```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
```

```properties
management.endpoints.web.exposure.include=health,sagaforge
```

`GET /actuator/sagaforge` returns the message counts per status (capped at 1,000 each) and the age of the oldest
unconsumed message. `CANCELLED` counts deadlines and scheduled commands cancelled before they were due; an
`UNCONSUMED` one may be a scheduled message that is not due yet:

```json
{ "counts": { "CANCELLED": 4, "CONSUMED": 120, "SET_ASIDE": 1, "UNCONSUMED": 3 }, "oldestUnconsumed": "PT2.5S",
  "leadership": { "role": "ACTIVE", "relayId": "7f3c…",
    "leader": { "holderId": "7f3c…", "holderHost": "orders-1", "fencingToken": 12,
                "acquiredAt": "2026-11-26T09:00:00Z", "expiresAt": "2026-11-26T09:12:30Z" } },
  "metadata": { "accessor": "mdc", "mdcKeys": ["correlationId"] },
  "schema": { "mode": "migrate", "version": "V7 (failure causes)", "check": "PASSED", "failures": 0, "warnings": 0 } }
```

With Postgres storage, `schema` shows the `initialize-schema` mode, the version in Saga Forge's history and the
startup schema check's result. `metadata` names the process-metadata accessor: `none`, `mdc` with the configured
`mdcKeys` (`saga-forge.metadata.mdc-keys`), or the class of an application `MetadataAccessor` bean.

The `sagaforge` health contributor is `DEGRADED` while no relay has led the message store for longer than one
leadership lease, otherwise `ATTENTION` while any message waits for an operator, and `UP` otherwise; a `setAside`
detail counts the waiting messages. Its details name this instance's `role`, the `fencingToken` and, on a standby,
the `leader` (`holderId@holderHost`). Spring Boot leaves both custom statuses out of the overall `/actuator/health`
unless they are in `management.endpoint.health.status.order`, so a set-aside message does not fail liveness checks or
deploy gates; alert on the `saga_forge.message_store.messages` gauge. Until 0.6.1 it made the contributor `DOWN`; to
keep that effect:

```properties
management.endpoint.health.status.order=down,out-of-service,attention,degraded,up,unknown
management.endpoint.health.status.http-mapping.attention=503
management.endpoint.health.status.http-mapping.degraded=200
```

Switch them off with `management.endpoint.sagaforge.enabled=false` and `management.health.sagaforge.enabled=false`.

### Operating sagas: the `sagas` endpoint and recovery

With Actuator present the starter also registers the `sagas` endpoint over the runtime's operations, with or without
a transport. Reads are on by default; expose them like any endpoint:

```properties
management.endpoints.web.exposure.include=health,sagaforge,sagas
```

- `GET /actuator/sagas?status=FAILED&status=COMPENSATION_FAILED&type=…&modifiedBefore=…&modifiedAfter=…&limit=50&cursor=…`
  returns one page of instances (oldest modified first), the `next` cursor and the counts per status. A bad parameter
  is a 400.
- `GET /actuator/sagas/{sagaId}` returns the instance and its lifecycle history; 404 if unknown. The saga's business
  state is never shown, and its context values only with `saga-forge.operations.expose-context-values=true`. The
  instance and every history entry show their process `metadata` (`{}` when none was captured), unredacted.
- `POST /actuator/sagas/{sagaId}/{action}` with `{"reason": "…"}` repairs one instance: `resume-compensation`
  (a `COMPENSATION_FAILED` or stalled `COMPENSATING` saga), `compensate` (a `CREATED`, `RUNNING` or `FAILED` saga) or
  `resolve` (marks a `FAILED` or `COMPENSATION_FAILED` saga as handled by hand). The authenticated principal's name is
  recorded as the operator; without one the answer is 401. A repair that does not apply is a 409 naming the reason
  (`WRONG_STATUS`, `ALREADY_RESOLVED`, `NOT_FOUND`) and the status.

The write operation is off until you allow it, and you should only allow it behind Spring Security with a role for
operators:

```properties
management.endpoint.sagas.access=unrestricted
```

The `sagaforge` health contributor adds the details `instances.compensationFailed` and `instances.failedUnresolved`
(sagas no operator has resolved yet); they never change its status.

Recovery sweeps run by default once a minute on every instance: a saga `COMPENSATING` and untouched for
`stall-age` resumes its compensation, and a saga still `CREATED` with no completed step after `abandonment-age` (its
first unit of work never committed) is reported in the log (`saga.recovery.startAbandoned`) or, with
`abandoned-start-policy=fail`, ended `FAILED`. Concurrent sweeps on several instances are safe: each repair re-checks
the instance under its lock. `report` is the default because a start ended `FAILED` no longer blocks its start event,
so a redelivery would start a second saga; a redelivered start event adopts a stranded `CREATED` instance instead.

### Set-aside messages: the `sagamessages` endpoint

With Actuator and the in-memory transport the starter registers the transport's `MessageOperations` as a bean and the
`sagamessages` endpoint over it, with the `sagas` endpoint's access model:

```properties
management.endpoints.web.exposure.include=health,sagaforge,sagas,sagamessages
# writes, behind Spring Security with an operator role
management.endpoint.sagamessages.access=unrestricted
```

- `GET /actuator/sagamessages?status=SET_ASIDE&kind=COMMAND&payloadType=…&sagaType=…&sagaId=…&orderingKey=…&limit=50&cursor=…`
  lists messages in append order (`status` defaults to `SET_ASIDE`, `limit` 1 to 500) with the `next` cursor; payloads
  are left out. A bad parameter is a 400.
- `GET /actuator/sagamessages/{messageId}` shows one message with its payload; 404 if unknown.
- `POST /actuator/sagamessages/{messageId}/{action}` with `{"reason": "…"}`, `action` `redeliver` or `discard`, by the
  authenticated principal: 401 without one, 400 for a blank reason or an unknown action, 404 for an unknown message,
  409 with the reason (`WRONG_STATUS`, `SENDER_REACTED`, `SENDER_REACTION_UNKNOWN`), the status and the `sagaId` when
  the action does not apply. A saga's command whose saga already reacted to its failure is never redelivered.

Without a transport, or under Spring Modulith interop (the messages live in Modulith's event publication registry), the
endpoint answers 503. An application `MessageOperations` bean replaces the transport's.

### Running several instances

Run as many instances of the application as you like over one Postgres database: nothing to configure. Each
instance's transport takes part in a leader election through the `saga_message_store_leader` table (in `schema.sql`;
existing databases apply `schema-upgrade-013.sql`). One relay is **active** and delivers every message, deadline and
scheduled command; the others are **standby** and only check whether the leadership is free. Every instance still
accepts requests, runs its sagas' units of work and appends to the message store.

- **Graceful stop** (`SIGTERM`, context close): the active relay finishes its in-flight deliveries and releases the
  leadership, and a standby takes over within `check-interval`.
- **Crash or network partition**: a standby takes over once the lease expires, within `lease-duration +
  check-interval` (35 s by default). The old leader stops leasing one `renew-interval` before its lease ends by its
  own clock, and the store refuses its leases once another relay holds a newer fencing token.
- Delivery stays at least once: a message the old leader was handling when it lost the leadership may run again on
  the new one, so command handlers keep passing their `CommandId` on.

```properties
# defaults; shorten for faster failover at the cost of more leadership round trips
saga-forge.transport.leadership.lease-duration=30s
saga-forge.transport.leadership.renew-interval=10s
saga-forge.transport.leadership.check-interval=5s
```

`renew-interval` and `check-interval` must be shorter than `lease-duration`, or startup fails naming the properties.

Spring Boot leaves a health status out of the overall `/actuator/health` unless it is in the status order. To make
a leaderless message store show in the overall status, add `DEGRADED`:

```properties
management.endpoint.health.status.order=down,out-of-service,degraded,up,unknown
management.endpoint.health.status.http-mapping.degraded=200
```

`GET /actuator/sagaforge` on any instance shows its `role` and the current leader, so an operator can tell which
instance delivers.

## Properties

| Property | Default | Meaning |
|---|---|---|
| `saga-forge.enabled` | `true` | Whether Saga Forge's auto-configuration is active. |
| `saga-forge.scan-packages` | none | Packages scanned for saga model classes in addition to the application's packages. |
| `saga-forge.storage.type` | detected | Which storage module to use when several are on the class path (`postgres`). |
| `saga-forge.storage.postgres.initialize-schema` | `never` | `migrate` applies Saga Forge's versioned migrations with Flyway, then checks the schema; `validate` checks it and fails on a missing or different table, column or constraint; `always` creates the tables in an empty database; `never` fails startup if they are missing and logs other differences. |
| `saga-forge.storage.postgres.migration.history-table` | `saga_forge_schema_history` | Saga Forge's own Flyway history table, apart from the application's. |
| `saga-forge.storage.postgres.migration.baseline-version` | unset | The version (1 to 6) an existing database without Saga Forge's history is at; replaces detection. |
| `saga-forge.runtime.max-total-retry-backoff` | `30s` | Longest total wait a step's `@RetryPolicy` may add up to; a longer policy fails startup. |
| `saga-forge.jmolecules.enabled` | `true` | Whether jMolecules' aggregate, event, command and command handler markers are recognised when `saga-forge-jmolecules` is on the class path. |
| `saga-forge.jmolecules.event-names` | `false` | Whether a jMolecules `@DomainEvent(namespace, name)` gives the event its stable name, stored in place of its class name. Off by default, so every event keeps its class name. |
| `saga-forge.outcome-events.enabled` | `true` | Whether a saga that ends records an outcome event (`SagaCompleted`, `SagaFailed` or `SagaCompensated`) with its last unit of work. |
| `saga-forge.command-failed-events.enabled` | `true` | Whether an outbox command sent outside any saga that fails for good is announced as a `CommandFailed` event, in the transaction that sets it aside. |
| `saga-forge.failures.final-types` | (none) | Exception class names classified final wherever they appear in a failure's cause chain (subclasses included): an outbox command is not retried, a step's `@RetryPolicy` stops. Each must be a `Throwable` that is not an `Error`; a type may not be in both lists. |
| `saga-forge.failures.transient-types` | (none) | Exception class names classified transient: retried by the transport's or the step's budget. |
| `saga-forge.failures.resilience4j.enabled` | `true` | Whether Resilience4j's `CallNotPermittedException` and `BulkheadFullException` are classified transient when `resilience4j-core` is on the class path. |
| `saga-forge.application-events.mode` | `in-transaction` | `in-transaction`: recorded events, and events published through `EventPublisher`, are published as Spring application events inside the transaction. `after-delivery` (deprecated, refused while the inbound route is on): published when the transport delivers them, after the commit. `none`: not published. |
| `saga-forge.application-events.inbound.enabled` | `true` | Whether events published through Spring's `ApplicationEventPublisher` (also Spring Data `@DomainEvents`) whose type a saga has a step for are stored for sagas, in the publishing transaction. |
| `saga-forge.transport.workers` | `4` | Delivery threads; messages of one aggregate always use the same one. |
| `saga-forge.transport.max-attempts` | `10` | Failed deliveries before a message is set aside for an operator. |
| `saga-forge.transport.commands` | (none) | Per outbox command type (keyed by class name): `max-attempts`, `initial-backoff`, `multiplier`, `max-backoff`. Each set value beats the type's `@Command(retry = @RetryPolicy(...))`, which beats the global settings. A key that names no outbox command of the model fails startup. |
| `saga-forge.transport.initial-backoff` | `1s` | Wait after a message's first failed delivery, doubled per further failure. |
| `saga-forge.transport.max-backoff` | `1m` | Longest wait between delivery attempts. |
| `saga-forge.transport.lease-duration` | `5m` | How long a leased message is reserved for this instance before another may take it. |
| `saga-forge.transport.poll-interval` | `500ms` | Longest wait between polls when nothing signals new messages. |
| `saga-forge.transport.lease-batch-size` | `100` | Most messages leased at once. |
| `saga-forge.transport.retention` | `7d` | How long consumed messages are kept. |
| `saga-forge.transport.retention-sweep-interval` | `1h` | How often consumed messages older than the retention are removed. |
| `saga-forge.transport.leadership.lease-duration` | `30s` | How long the delivering instance's leadership of the message store lasts without renewal; a standby takes over after it expires. |
| `saga-forge.transport.leadership.renew-interval` | `10s` | How often the delivering instance renews its leadership; shorter than the lease duration. |
| `saga-forge.transport.leadership.check-interval` | `5s` | How often a standby instance tries to take over; shorter than the lease duration. |
| `saga-forge.transport.modulith-interop` | `true` | Whether the transport keeps its messages in Spring Modulith's registry when it is present. |
| `saga-forge.telemetry.enabled` | `true` | Whether the application's OpenTelemetry instance is handed to the runtime and the transport. |
| `saga-forge.telemetry.tracing.enabled` | `true` | Whether saga spans are recorded. |
| `saga-forge.telemetry.metrics.enabled` | `true` | Whether saga metrics are recorded. |
| `saga-forge.telemetry.record-association-values` | `false` | Record association values (an order id, say) on spans. |
| `saga-forge.telemetry.record-contents` | `false` | Record saga event and command contents (`toString`, at most 1,000 characters) on spans. |
| `saga-forge.telemetry.record-failure-messages` | `false` | Record failure messages and exception events on spans; the failure's type is always recorded. |
| `saga-forge.telemetry.instance-count-interval` | `30s` | How often the `saga_forge.instances` gauge recounts the sagas by status. |
| `saga-forge.recovery.enabled` | `true` | Whether the runtime runs recovery sweeps on its own. |
| `saga-forge.recovery.interval` | `1m` | The time between two sweeps. |
| `saga-forge.recovery.stall-age` | `5m` | How long a compensating saga stays untouched before a sweep resumes it. |
| `saga-forge.recovery.batch-size` | `100` | Most sagas of each kind one sweep handles (1 to 1,000). |
| `saga-forge.recovery.abandonment-age` | `15m` | How long a created saga with no completed step waits before a sweep handles it. |
| `saga-forge.recovery.abandoned-start-policy` | `report` | `report` logs and counts an abandoned start; `fail` ends it `FAILED`. |
| `saga-forge.operations.expose-context-values` | `false` | Whether the `sagas` endpoint shows a saga's context values; they may hold personal data. |
| `saga-forge.metadata.mdc-keys` | (none) | SLF4J MDC keys captured into a saga's metadata when it starts or a message is sent, and put back in the MDC while its steps, handlers and compensations run. Empty means no metadata is captured. |

Your IDE completes all of them from the starter's configuration metadata.

## Overrides

**Your own runtime.** The lifecycles still start it, and the transport around it:

```java
@Bean
SagaRuntime sagaRuntime(StorageProvider storage, SagaContextStore contexts, TransactionBoundary transactions,
        EventDispatcher dispatcher, Outbox outbox) {
    return SagaRuntime.builder().register(OrderProcessingSaga.class, PaymentService.class, Order.class)
            .storage(storage).contextStore(contexts).transactions(transactions)
            .dispatcher(dispatcher).outbox(outbox).build();
}
```

**Adjusting the assembled runtime.** A `SagaRuntimeCustomizer` bean changes the builder after the starter's own
settings and before the runtime is built; several apply in `@Order` order, so a later one wins:

```java
@Bean
SagaRuntimeCustomizer orderIds() {
    return builder -> builder.sagaIds(() -> "order-saga-" + UUID.randomUUID());
}
```

A customizer that throws fails startup. The Spring context test mode (`saga-forge-spring-boot-test`) uses one to set
its clock-driven retries, ids and command recording.

**Aggregates without Spring Data.** A client loader and saver win over a repository for their aggregate type:

```java
@Component
class OrderStore {
    @AggregateLoader Order load(String orderId) { ... }
    @AggregateSaver void save(Order order) { ... }
}
```

Or replace the Spring Data resolver for every aggregate:

```java
@Bean
AggregateResolver aggregateResolver(EntityManager entityManager) {
    return new JpaAggregateResolver(entityManager);   // your AggregateResolver
}
```

**Tracing or metrics around every delivery.** Wrap the runtime's receiver:

```java
@Bean
EventReceiverCustomizer tracing(Tracer tracer) {
    return receiver -> event -> {
        try (var span = tracer.start(event.getClass().getSimpleName())) {
            return receiver.receive(event);
        }
    };
}
```

**Model classes outside the application's packages**, such as a shared library:

```java
@Bean
SagaModelContributor billingModel() {
    return () -> List.of(BillingSaga.class, InvoiceService.class, Invoice.class);
}
```

The same works by property: `saga-forge.scan-packages=com.example.billing`.

**Switches:**

```properties
saga-forge.application-events.mode=none
saga-forge.storage.postgres.initialize-schema=validate
saga-forge.enabled=false
```

### Failure classification and Resilience4j

Every failure of a step or an outbox command is classified once, in this order: an `Error` is never retried; then the
`FailureClassifier` beans and `saga-forge.failures.*`, first verdict wins (the property's type lists first, then the
beans in `@Order`, Resilience4j's adapter last); then the `TransientFailure`/`FinalFailure` markers; then a step's
`retryOn`. The same composition reaches the runtime and the transport. Define a `FailureClassifiers` bean to replace
the whole composition.

```properties
saga-forge.failures.final-types=com.example.billing.CreditRejected
saga-forge.transport.commands[com.example.billing.ChargeCard].max-attempts=3
```

Resilience4j's annotations work on a `@CommandHandler` bean that is proxied by class (Spring Boot's default). An
interface-based (JDK) proxy of a handler bean fails startup, naming the bean: set
`spring.aop.proxy-target-class=true` or remove the interface proxy. See the guide's recipe "Resilience4j inside a
command handler".

## Optional dependencies

The starter declares these as optional; add them to use the feature:

| Dependency | For |
|---|---|
| `org.flywaydb:flyway-core`, `org.flywaydb:flyway-database-postgresql` | `saga-forge.storage.postgres.initialize-schema=migrate` |
| `spring-boot-starter-actuator` | the `sagaforge` and `sagas` endpoints and the health contributor |

## Gotchas

- **Saga beans are prototype-scoped.** A saga object is created for every unit of work. Declare a saga as a bean only
  to inject collaborators, and give it `@Scope("prototype")`. A singleton saga bean fails startup.
- **One bean, one outbox role.** With `saga-forge.application-events.mode=in-transaction` (the default) the starter
  wraps every `Outbox` bean to publish recorded events to Spring. A bean registered as both the `Outbox` and the
  `EventDispatcher` (its `@Bean` method returns a type that is both) stays the dispatcher; one registered as an
  `Outbox` only stays an outbox only, whatever its object implements; a bean registered as an `Outbox` and any other
  Saga Forge SPI (a `MessageStore`, say) fails startup: register the outbox as a bean of its own.
- **A plain `@EventListener` runs inside the saga's unit of work.** It sees the event before the commit, and its
  failure rolls the unit of work back. Listeners in other modules should use `@ApplicationModuleListener` or
  `@TransactionalEventListener`.
- **`initialize-schema=always` is for development.** It creates the tables in an empty database and never alters
  existing ones. In production, use `migrate` (Flyway) or `validate` (Liquibase, DBA-managed DDL). Never copy Saga
  Forge's migrations into your own migration location: the version numbers would clash with yours.
- **Spring Boot's Flyway and Saga Forge's are separate.** `spring.flyway.*` doesn't configure Saga Forge's
  migrations, and `spring.flyway.enabled=false` doesn't stop them. Saga Forge's history starts with a baseline row at
  version 0 when your own tables are already in the schema.
- **One runtime per application.**
- **The `@AggregateIdentifier` type must convert to the repository's id type** through the application's
  `ConversionService`. Startup fails naming both types otherwise.
- **`SagaContext` values are JSON scalars on Postgres:** `String`, `Boolean`, `Integer`, `Long`, `Double`, lists and
  maps. Keep a `BigDecimal` as its plain string.
- **Spring Data maps constructor parameters by name.** Compile with `-parameters`; Spring Boot's parent POM does this
  for you.
- **Saga deadlines need Saga Forge's own message log**, not Spring Modulith interop (see "With Spring Modulith").
- **An event a step of its own saga runs is not passed on to other saga types.** Give the second saga an event of its
  own (memory.md G-ENG-24).

## Testing

Test a saga without a context, database or transport with the saga test fixture (`saga-forge-test`, test scope).
Hand it the beans it needs, built by hand with test doubles or taken from a context:

```java
SagaFixture fixture = SagaFixture.of(OrderProcessingSaga.class, Order.class)
        .handlers(new PaymentService(provider))
        .build();
fixture.givenAggregates(Order.create("o-1", true))
        .when(new OrderCreatedEvent("o-1", amount))
        .expectEndedWith("completeOrder");
```

`OrderSagaFixtureTest` in `saga-forge-example-spring` is the complete test. A helper that builds the fixture from an
application context is not available yet (memory.md G-009-01).

## When startup fails

Every misconfiguration stops the application with Spring Boot's failure analysis, naming the class, bean, property or
module and what to do. For example, without a storage module:

```text
***************************
APPLICATION FAILED TO START
***************************

Description:

No Saga Forge storage module is on the class path; a saga needs durable storage.

Action:

Add saga-forge-storage-postgres (the supported storage module), or define your own StorageProvider and SagaContextStore beans.
```

An invalid saga model lists every error at once, such as a step whose event type no other step accepts or a handler
parameter no bean supplies.
