# Contract: Starter Integration (Classifiers, Resilience4j, Handler Proxies, Outbox Wrapping)

Covers FR-017 to FR-022, FR-024. Research: [R8](../research.md#r8-resilience4j) to
[R12](../research.md#r12-observability).

## S1 Properties

| Property | Type | Default | Effect |
|---|---|---|---|
| `saga-forge.failures.final-types` | list of class names | empty | `ExceptionTypeClassifier.finalOn` |
| `saga-forge.failures.transient-types` | list of class names | empty | `ExceptionTypeClassifier.transientOn` |
| `saga-forge.failures.resilience4j.enabled` | boolean | `true` | registers the Resilience4j classifier when on the class path |
| `saga-forge.transport.commands[<class>].max-attempts` / `initial-backoff` / `multiplier` / `max-backoff` | int / Duration / double / Duration | unset | per-command budget override |
| `saga-forge.command-failed-events.enabled` | boolean | `true` | `SagaRuntime.Builder.commandFailedEvents` |

An unknown class name, a non-`Throwable`, an `Error` type or a type in both lists fails startup with an analysed
message naming the property entry. `ReadmePropertiesTest` keeps the starter README in step.

## S2 Composition

One `FailureClassifiers` bean: the property classifier first (only when a type is listed), then application
`FailureClassifier` beans by `@Order`/`Ordered`, the Resilience4j classifier last. An application `FailureClassifiers`
bean replaces it. The same bean goes to `SagaRuntime.Builder.failureClassifiers` and
`InMemoryTransport.Builder.failureClassifiers`; the Spring test mode does the same with the fixture's infrastructure.

## S3 Resilience4j

- `CallNotPermittedException` → `TRANSIENT`; `BulkheadFullException` → `TRANSIENT`; nothing else; matched along the
  cause chain.
- `ignoreExceptions` and `recordExceptions` are not read.
- Test: a class-proxied `@CommandHandler` bean with `@CircuitBreaker`: advice runs once per handling; with the breaker
  forced open, the relay records a failure with a due time and the saga does not compensate until the budget is spent
  (SC-005).

## S4 Handler proxies

At runtime start, for each handler host type with exactly one bean, the bean instance must be an instance of the host
type. Otherwise: `SagaForgeConfigurationException`, description "Bean '<name>' hosts @CommandHandler methods of <class>
but is a <proxy class> (an interface-based proxy)", action "Use class-based proxies (spring.aop.proxy-target-class=true,
Spring Boot's default) or remove the interface-based proxy from this bean."

## S5 Outbox wrapping

`ApplicationEventPublishingOutbox.wrap(outbox, publisher)`:

| Bean implements | Result |
|---|---|
| `Outbox` | `ApplicationEventPublishingOutbox` (unchanged) |
| `Outbox` and `EventDispatcher` | a wrapper implementing both; `dispatch` delegates to the bean |
| `Outbox` and another `core.spi` interface | startup fails: "Bean '<name>' implements Outbox and <iface>; register the outbox as a bean of its own" |

## S6 Actuator

`sagaforge` endpoint gains:

```json
"failures": {
  "classifiers": ["ExceptionTypeClassifier[final=[com.acme.InsufficientCredit], transient=[]]",
                  "com.acme.RateLimitClassifier", "Resilience4jFailureClassifier"],
  "commandBudgets": { "com.acme.ChargeCard": { "maxAttempts": 8, "origin": "annotation" } },
  "commandFailedEvents": true
}
```

## S7 Lazy connection probe (G-ADOPT-17)

`LazyConnectionContainerTest` (`@Tag("container")`): a `LazyConnectionDataSourceProxy` in front of Hikari for the
transaction manager; a service handler waits on a latch before its first statement; while it waits the test records
Hikari's active connections and `pg_stat_activity` rows `idle in transaction`. The assertion encodes the measured
result; the recipe states it.
