# Design Document: Saga Forge Framework

## Overview

This design covers the foundational layer of Saga Forge: the annotation definitions, multi-module Maven project structure, module dependency boundaries, core interfaces/contracts, and an example saga demonstrating the programming model.

The framework follows an annotation-driven, declarative approach inspired by Axon Framework's saga model. Developers declare sagas as plain Java classes annotated with `@Saga`, define lifecycle boundaries with `@StartSaga`/`@EndSaga`, correlate events to saga instances via `@SagaStep(associationProperty = "...")`, and wire compensation logic with `@SagaCompensation(forStep = "...")`. Domain events and commands are marked with `@DomainEvent` and `@Command` annotations respectively. A step reacts to one domain event and returns `void`; it dispatches zero or more commands through a `CommandGateway` field, and each command is routed to the single `@CommandHandler` for its type (an `@Aggregate` method or constructor, or a service method). Steps do not emit or return commands (updated by `specs/002-transactional-step-sequence`, which supersedes the earlier "step returns a command" flow).

**What is in scope:**
- All 8 original annotation definitions (`@Saga`, `@SagaId`, `@StartSaga`, `@EndSaga`, `@SagaStep`, `@SagaCompensation`, `@DomainEvent`, `@Command`), plus the five added by `specs/002-transactional-step-sequence` (`@CommandHandler`, `@Aggregate`, `@AggregateIdentifier`, `@AggregateLoader`, `@AggregateSaver`)
- `AnnotationScanner` interface and a reflection-based validation implementation, covering a single saga class (`validate`) and a whole model of sagas, handlers, loaders, savers, aggregates, events, and commands (`validateAll`, returning `ValidationReport`)
- Multi-module Maven project structure with parent POM and 5 child modules
- `StorageProvider` and `EventDispatcher` SPI interfaces (contracts only)
- `OrderProcessingSaga` example with domain events and commands

**What is out of scope:**
- Saga engine runtime implementation
- Storage provider implementations (Postgres, MongoDB, MySQL)
- Event transport implementations (in-memory, Kafka, RabbitMQ)
- Spring Boot auto-configuration internals
- Actual pub/sub event delivery implementation

**Key design decisions:**
- Java 24 minimum, leveraging records for immutable event/command types
- All annotations live in `saga-forge-core` with zero external dependencies
- SPI interfaces use Java's `ServiceLoader` pattern for pluggability
- Annotation validation is separated from runtime execution — the `AnnotationScanner` validates at startup, the engine (future spec) executes at runtime
- Steps are `void` event handlers; commands are dispatched through the transport-agnostic `CommandGateway` contract (`io.github.gkosharovdev.sagaforge.core.command`), never returned from a step (`specs/002-transactional-step-sequence` FR-006, FR-007)

## Architecture

### Module Dependency Graph

```mermaid
graph TD
    A[saga-forge-core] --> |no deps| A
    B[saga-forge-storage-postgres] --> A
    C[saga-forge-storage-mongodb] --> A
    D[saga-forge-storage-mysql] --> A
    E[saga-forge-spring-boot-starter] --> A
    T1[saga-forge-transport-inmemory] --> A
    T2[saga-forge-transport-kafka] --> A
    T3[saga-forge-transport-rabbitmq] --> A
    B --> F[PostgreSQL Driver]
    C --> G[MongoDB Driver]
    D --> H[MySQL Driver]
    E --> I[Spring Boot Autoconfigure]
    T2 --> J[Kafka Client]
    T3 --> K[RabbitMQ Client]
```

Event transport modules follow the same pluggable pattern as storage modules: each depends only on `saga-forge-core` and the respective transport client library. The `saga-forge-transport-inmemory` module has no external dependencies beyond core.

### Package Layout

```
saga-forge/
├── pom.xml                              (parent POM, Java 24, module list)
├── saga-forge-core/
│   ├── pom.xml                          (zero external deps)
│   └── src/main/java/io/github/gkosharovdev/sagaforge/
│       ├── core/
│       │   ├── annotation/              (all 13 annotations)
│       │   │   ├── Saga.java
│       │   │   ├── SagaId.java
│       │   │   ├── StartSaga.java
│       │   │   ├── EndSaga.java
│       │   │   ├── SagaStep.java
│       │   │   ├── SagaCompensation.java
│       │   │   ├── DomainEvent.java
│       │   │   ├── Command.java
│       │   │   ├── CommandHandler.java       (spec 002)
│       │   │   ├── Aggregate.java            (spec 002)
│       │   │   ├── AggregateIdentifier.java  (spec 002)
│       │   │   ├── AggregateLoader.java      (spec 002)
│       │   │   └── AggregateSaver.java       (spec 002)
│       │   ├── command/                 (CommandGateway contract, spec 002)
│       │   ├── scanner/                 (annotation validation)
│       │   │   ├── AnnotationScanner.java        (interface)
│       │   │   ├── SagaValidationResult.java     (per-class validation result)
│       │   │   ├── ValidationReport.java         (whole-model result, spec 002)
│       │   │   └── ReflectiveAnnotationScanner.java (implementation)
│       │   └── spi/                     (contracts for future modules)
│       │       ├── StorageProvider.java
│       │       ├── EventDispatcher.java
│       │       └── SagaInstance.java
│       └── test/java/...               (unit + property tests)
├── saga-forge-storage-postgres/
│   ├── pom.xml                          (depends: core + pg driver)
│   └── src/main/java/...               (future spec)
├── saga-forge-storage-mongodb/
│   ├── pom.xml                          (depends: core + mongo driver)
│   └── src/main/java/...               (future spec)
├── saga-forge-storage-mysql/
│   ├── pom.xml                          (depends: core + mysql driver)
│   └── src/main/java/...               (future spec)
├── saga-forge-spring-boot-starter/
│   ├── pom.xml                          (depends: core + spring-boot-autoconfigure)
│   └── src/main/java/...               (future spec)
└── saga-forge-example/
    ├── pom.xml                          (depends: core)
    └── src/main/java/io/github/gkosharovdev/sagaforge/example/
        ├── OrderProcessingSaga.java     (void steps + CommandGateway field, per spec 002)
        ├── events/
        │   ├── OrderCreatedEvent.java
        │   ├── PaymentProcessedEvent.java
        │   └── OrderCompletedEvent.java
        └── commands/
            ├── ProcessPaymentCommand.java
            ├── ReserveStockCommand.java
            └── RequestDeliveryCommand.java
```

The example layout above predates `specs/002-transactional-step-sequence`; that feature adds the example's `@CommandHandler`, `@Aggregate`, `@AggregateLoader`, and `@AggregateSaver` types. The module source is the current file list.

### Design Rationale

1. **Annotations in core, zero deps**: The `saga-forge-core` module has no transitive dependencies. Consumers who only need annotations (e.g., for compile-time checking) pull in nothing extra. This follows the Effective Java principle of minimizing dependencies.

2. **SPI interfaces over abstract classes**: `StorageProvider` and `EventDispatcher` are interfaces, not abstract classes. This allows storage modules to extend database-specific base classes while implementing the SPI contract. Follows Interface Segregation (SOLID).

3. **Validation separated from execution**: The `AnnotationScanner` validates annotation correctness at startup (this spec). The saga engine executes sagas at runtime (future spec). This separation follows Single Responsibility (SOLID) and makes the scanner independently testable.

4. **Records for events and commands**: Java records are ideal for `@DomainEvent` and `@Command` types — they're immutable, have built-in `equals`/`hashCode`, and clearly communicate value semantics.

5. **Example module as a separate Maven module**: The `saga-forge-example` module depends only on `saga-forge-core` and serves as both documentation and a compile-time validation that the annotation model works end-to-end.

6. **EventDispatcher is transport-agnostic (locality decoupling)**: The `EventDispatcher` SPI makes zero assumptions about whether the event publisher and the target saga instance are co-located in the same JVM. This is a deliberate architectural decision. In a single-instance deployment, an in-memory `EventDispatcher` implementation routes events directly via method invocation. In a distributed deployment, a broker-backed implementation (Kafka, RabbitMQ) serializes the domain event, publishes it to a topic/queue, and a consumer on the instance hosting the target saga deserializes and delivers it. The SPI contract is identical in both cases — only the transport changes. This mirrors how `StorageProvider` decouples persistence from the storage backend. Concrete transport implementations (`saga-forge-transport-inmemory`, `saga-forge-transport-kafka`, `saga-forge-transport-rabbitmq`) are separate modules addressed in future specs.

## Components and Interfaces

### Annotations

All annotations reside in `io.github.gkosharovdev.sagaforge.core.annotation`.

#### @Saga
```java
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Saga {
}
```
Marks a class as a saga definition. Only concrete classes (not interfaces or abstract classes) are valid targets. The `AnnotationScanner` enforces this constraint.

#### @SagaId
```java
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface SagaId {
}
```
Marks exactly one `String` field per `@Saga` class as the saga instance identity. The scanner validates cardinality (exactly one) and type (`String`).

#### @StartSaga
```java
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface StartSaga {
}
```
Marks the method that creates a new saga instance. Must co-occur with `@SagaStep`. Exactly one per saga class.

#### @EndSaga
```java
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface EndSaga {
}
```
Marks a method that terminates a saga instance. Must co-occur with `@SagaStep`. At least one per saga class.

#### @StartCompensation
```java
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface StartCompensation {
}
```
Marks the step that handles a business-failure event (`specs/006-saga-compensation` FR-001). Must co-occur with `@SagaStep` and never with `@StartSaga` or `@EndSaga` (R20). Its method name is the failure outcome recorded in the instance's `CompensationTrigger`, the way an `@EndSaga` step's name is the success outcome. When its unit of work commits, the instance enters `COMPENSATING` and the engine compensates every other completed step, most recently completed first. Zero or more per saga class; R3 still requires at least one `@EndSaga`.

#### @SagaStep
```java
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface SagaStep {
    String associationProperty();
    RetryPolicy retry() default @RetryPolicy;   // specs/005-step-retry
}
```
Marks an event-handling method. The `associationProperty` names the field on the incoming `@DomainEvent` class used to correlate the event to the correct saga instance. The method must accept exactly one parameter whose type is annotated with `@DomainEvent`, must return `void` (commands are dispatched through the saga's `CommandGateway` field), and no two `@SagaStep` methods of one saga may react to the same event type (`specs/002-transactional-step-sequence` FR-001, FR-006).

`retry` declares how often the engine may run the step's unit of work and how long it waits in between (`specs/005-step-retry` FR-011). The default is one attempt, so a step without a policy behaves as before 005.

#### @RetryPolicy
```java
@Target({})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RetryPolicy {
    int maxAttempts() default 1;                         // attempts including the first, >= 1
    long initialBackoffMillis() default 0;               // wait before attempt 2, >= 0
    double multiplier() default 1.0;                     // growth per further attempt, >= 1.0 (1.0 = fixed)
    long maxBackoffMillis() default 0;                   // cap on one wait; 0 = same as initialBackoffMillis
    Class<? extends Throwable>[] retryOn() default {};   // unmarked failure types treated as transient
}
```
Used only as the value of `@SagaStep.retry`. Framework-owned primitive data, not an alias of a third-party retry annotation (Constitution Principle II). The wait before attempt `k >= 2` is `min(initialBackoffMillis * multiplier^(k-2), cap)`. Which failures are retried is decided with the core markers `TransientFailure` / `FinalFailure` and `retryOn` (`specs/005-step-retry/contracts/retry-policy.md`); the total wait is bounded by the engine at startup, which the scanner cannot check.

#### @SagaCompensation
```java
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface SagaCompensation {
    String forStep();
}
```
Marks a compensation handler. The `forStep` attribute references the method name of the `@SagaStep` to compensate. The scanner validates that the referenced method exists and is annotated with `@SagaStep` (R6). Since `specs/006-saga-compensation` the method returns `void`, declares no parameter or one parameter of type `core.compensation.CompensationTrigger`, and is not itself a `@SagaStep` (R21); at most one compensation targets a step, and none targets a `@StartCompensation` step (R22). The engine runs it, in its own saga-scoped unit of work, when the saga compensates after the targeted step committed (`specs/006-saga-compensation/contracts/compensation-run.md`).

#### @DomainEvent
```java
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface DomainEvent {
    Class<?> aggregate();
}
```
Marks a domain event class. The required `aggregate` attribute names the event's aggregate type, which must be annotated with `@Aggregate`, and the event type must declare exactly one `@AggregateIdentifier` field (`specs/002-transactional-step-sequence` FR-008, FR-014; this supersedes the earlier attribute-less marker). The scanner validates that `@SagaStep` method parameters are annotated with this.

#### @Command
```java
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Command {
    CommandDelivery delivery() default CommandDelivery.IN_UNIT_OF_WORK;
}

public enum CommandDelivery { IN_UNIT_OF_WORK, OUTBOX }
```
Marker annotation for command classes. A step dispatches a command through the `CommandGateway` (`void send(Object command)`), which routes it to the single `@CommandHandler` for its type; steps do not return commands. A command type declares at most one `@AggregateIdentifier` field, and exactly one when it is handled by an `@Aggregate` instance method (`specs/002-transactional-step-sequence` FR-006, FR-007, FR-011, FR-014).

`delivery` (`specs/007-in-memory-transport` FR-010): `IN_UNIT_OF_WORK` (default) runs the handler synchronously inside the sender's unit of work, as above. `OUTBOX` makes `send` store the command in the unit of work's `Outbox` instead, with the `CommandId` assigned at send time; it is handled after that unit of work commits, in a unit of work of its own, through `CommandReceiver` (Property 35). A outbox command whose type has no handler fails at `send` (`NoCommandHandlerException`) and, for types visible to `validateAll`, at validation (R23).

#### @CommandHandler
```java
@Target({ElementType.METHOD, ElementType.CONSTRUCTOR})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface CommandHandler {
}
```
Marks the handler of one command type (`specs/002-transactional-step-sequence` FR-009 to FR-011). It may sit on an `@Aggregate` instance method (the target aggregate is loaded first), an `@Aggregate` constructor or static factory method (a creation handler), or a method of a non-aggregate service class, but never on a `@Saga` class. A handler declares exactly one `@Command`-typed parameter (other parameters are permitted), and each command type has at most one handler across the validated model.

#### @Aggregate
```java
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Aggregate {
}
```
Marks an aggregate type. It must declare exactly one `@AggregateIdentifier` field (FR-014).

#### @AggregateIdentifier
```java
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface AggregateIdentifier {
}
```
Marks the identity field of an `@Aggregate`, `@DomainEvent`, or `@Command` type: exactly one on aggregates and events, at most one on commands (FR-014). Record components annotated with it count through their backing field.

#### @AggregateLoader
```java
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface AggregateLoader {
}
```
Marks a client-owned method that loads an aggregate by its identifier: exactly one parameter, returning an `@Aggregate` type; at most one loader per aggregate type (FR-013, FR-014). No Saga Forge type has to be implemented or extended.

#### @AggregateSaver
```java
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface AggregateSaver {
}
```
Marks a client-owned method that saves an aggregate: exactly one `@Aggregate`-typed parameter; at most one saver per aggregate type (FR-013, FR-014).

### AnnotationScanner Interface

```java
package io.github.gkosharovdev.sagaforge.core.scanner;

/**
 * Validates saga class definitions against the annotation model rules.
 * Implementations discover and validate @Saga-annotated classes at startup.
 */
public interface AnnotationScanner {

    /**
     * Validates a single saga class against all annotation rules.
     *
     * @param sagaClass the class annotated with @Saga
     * @return validation result containing any errors found
     * @throws IllegalArgumentException if sagaClass is null
     */
    SagaValidationResult validate(Class<?> sagaClass);

    /**
     * Validates a whole model (sagas, handler/loader/saver hosts, aggregates, events, commands)
     * in one pass, reporting all errors rather than stopping at the first (spec 002 FR-026).
     *
     * @throws IllegalArgumentException if classes is null or contains a null element
     */
    ValidationReport validateAll(Collection<Class<?>> classes);
}
```

`validateAll` validates the passed-in classes followed by the `@Aggregate`, `@DomainEvent`, and `@Command` types reached from their signatures (`@SagaStep` parameters, `@CommandHandler` `@Command` parameters, `@AggregateLoader` return types, `@AggregateSaver` parameters). Each class is validated once:

- each passed-in `@Saga` class gets every `validate(Class<?>)` rule;
- each passed-in non-saga class declaring a `@CommandHandler`, `@AggregateLoader`, or `@AggregateSaver` (a host) gets the handler, loader, and saver rules;
- every `@Aggregate`, `@DomainEvent`, and `@Command` type, passed in or reached, gets the identifier rules. Reached types get only these rules, their own signatures are not followed, and `@DomainEvent.aggregate()` is checked but not followed;
- cross-class rules (one handler per command, one loader and one saver per aggregate, identifier on commands of aggregate instance handlers) are evaluated over the passed-in hosts and reported as model errors.

Every passed-in saga and host gets a `SagaValidationResult`, even when valid; other aggregate, event, or command types get one only when they have errors. Classes no rule applies to are ignored.

### ValidationReport

```java
package io.github.gkosharovdev.sagaforge.core.scanner;

/**
 * Immutable result of validateAll: one result per validated class plus cross-class errors.
 */
public record ValidationReport(
    List<SagaValidationResult> classResults,
    List<String> modelErrors
) {
    // Rejects null lists and null elements (IllegalArgumentException); copies both lists.

    public boolean isValid() {  // every class result valid and modelErrors empty
        ...
    }

    public List<String> allErrors() {  // class errors in result order, then model errors
        ...
    }
}
```

### SagaValidationResult

```java
package io.github.gkosharovdev.sagaforge.core.scanner;

import java.util.List;

/**
 * Immutable result of validating a @Saga-annotated class.
 *
 * @param sagaClass  the validated class
 * @param errors     list of validation error messages (empty if valid)
 */
public record SagaValidationResult(
    Class<?> sagaClass,
    List<String> errors
) {
    public SagaValidationResult {
        errors = List.copyOf(errors);
    }

    public boolean isValid() {
        return errors.isEmpty();
    }
}
```

### ReflectiveAnnotationScanner

The concrete implementation uses Java reflection to validate all annotation rules:

**Validation rules enforced (mapped to requirements):**

| Rule | Requirement | Description |
|------|-------------|-------------|
| R1 | 1.3, 1.4 | Class must be annotated with `@Saga`, must be concrete (not interface/abstract) |
| R2 | 2.3, 2.4 | Exactly one `@SagaId` field of type `String` |
| R3 | 3.3, 3.4 | Exactly one `@StartSaga` method, at least one `@EndSaga` method |
| R4 | 3.5, 3.6, 3.7 | `@StartSaga`/`@EndSaga` methods must also have `@SagaStep` |
| R5 | 4.4, 4.5, 4.6 | `@SagaStep` methods: exactly one param, param type annotated with `@DomainEvent` |
| R6 | 5.4, 5.5 | `@SagaCompensation.forStep` references existing `@SagaStep` method |
| R7 | — (feature spec `specs/001-core-lifecycle-context` FR-008) | At most one field whose declared type is `SagaContext` (optional; recognized by declared type only, no marker annotation) |
| R8 | — (`specs/002-transactional-step-sequence` FR-006) | Every `@SagaStep` method returns `void` |
| R9 | — (spec 002 FR-001) | No two `@SagaStep` methods of one saga react to the same event type (only single-parameter steps are compared) |
| R10 | — (spec 002 FR-010) | A `@Saga` class declares no `@CommandHandler` method |
| R11 | — (spec 002 FR-007, research §1) | At most one field whose declared type is `CommandGateway` on a `@Saga` class (optional; recognized by declared type only) |
| R12 | — (spec 002 FR-009) | Each `@CommandHandler` method or constructor declares exactly one `@Command`-typed parameter (host rule, `validateAll` only) |
| R13 | — (spec 002 FR-011) | No `@Command` type is handled by more than one `@CommandHandler` across the model (model rule, `validateAll` only) |
| R14 | — (spec 002 FR-014) | Exactly one `@AggregateIdentifier` field on each `@Aggregate` and `@DomainEvent` type; at most one on each `@Command` type (`validateAll` only) |
| R15 | — (spec 002 FR-014) | A command handled by a non-static `@Aggregate` method declares an `@AggregateIdentifier` field (model rule, `validateAll` only) |
| R16 | — (spec 002 FR-014) | `@DomainEvent(aggregate = X.class)` names a class annotated `@Aggregate` (`validateAll` only) |
| R17 | — (spec 002 FR-013) | `@AggregateLoader`: exactly one parameter, returns an `@Aggregate` type; `@AggregateSaver`: exactly one `@Aggregate`-typed parameter (host rule, `validateAll` only) |
| R18 | — (spec 002 FR-014) | At most one well-formed `@AggregateLoader` and one well-formed `@AggregateSaver` per aggregate type (model rule, `validateAll` only) |
| R19 | — (`specs/005-step-retry` FR-012) | Every `@SagaStep.retry` policy is valid: `maxAttempts >= 1`; `initialBackoffMillis >= 0`; `multiplier` finite and `>= 1.0`; `maxBackoffMillis` is `0` or `>= initialBackoffMillis`; `retryOn` names no `java.lang.Error` type; with `maxAttempts == 1` every other attribute keeps its default. Which failures a valid policy retries is decided by the failure classification of Property 52 (classifiers first, then the markers, then `retryOn`); R19 checks only the values |
| R20 | — (`specs/006-saga-compensation` FR-001a) | `@StartCompensation` methods also carry `@SagaStep` and carry neither `@StartSaga` nor `@EndSaga` |
| R21 | — (`specs/006-saga-compensation` FR-009, FR-010) | `@SagaCompensation` methods return `void`, declare no parameter or exactly one parameter of type `CompensationTrigger`, and are not `@SagaStep` methods |
| R22 | — (`specs/006-saga-compensation` FR-008) | At most one `@SagaCompensation` targets a given step, and none targets a `@StartCompensation` step |
| R23 | — (`specs/007-in-memory-transport` FR-010) | Each `@Command(delivery = OUTBOX)` type among the classes passed to `validateAll` is handled by a `@CommandHandler` of a passed-in host (model rule, `validateAll` only; R13 already rejects more than one) |
| R24 | 40 (`specs/017-saga-deadlines` FR-009, FR-010) | Each `@StartDeadline` name is non-blank and declared at most once per step (several steps may start it; a later start replaces an open one); it has exactly one `@DeadlineExpired` step, and every `@DeadlineExpired` names a deadline the saga starts; `@StartDeadline` and `@DeadlineExpired` appear only on `@SagaStep` methods |
| R25 | 40 (`specs/017-saga-deadlines` FR-009) | A `@StartDeadline` declares exactly one of `duration` and `durationFrom`; a fixed `duration` that is not a `${...}` placeholder is an ISO-8601 duration that is not negative |
| R26 | 41 (`specs/017-saga-deadlines` FR-012) | Every `cancelledBy` name is a `@SagaStep` method of the saga and not the deadline's own `@DeadlineExpired` step |
| R27 | 40 (`specs/017-saga-deadlines` FR-010) | A `@DeadlineExpired` step takes no parameter or one `DeadlineReached` and declares no `associationProperty`; every other `@SagaStep` declares a non-blank `associationProperty` (its default is `""` since 017) |
| R28 | 40 (`specs/017-saga-deadlines` FR-010) | A `@DeadlineExpired` step is not `@StartSaga` |
| R29 | 41 (`specs/017-saga-deadlines` FR-012) | A step that is `@StartCompensation` or `@EndSaga` carries no `@StartDeadline` (leaving `RUNNING` would cancel it at once) |
| R30 | 48 (`specs/016-marker-spi-jmolecules` FR-005, FR-006) | No type has two roles (in one vocabulary or across vocabularies), and no type has identifier members from two vocabularies naming different members: `"{Type} is marked {marker1} ({role1}) and {marker2} ({role2}); a type has one role"` / `"{Type} names different identifiers: {marker1} {member1}, {marker2} {member2}"` (model rule, `validateAll` only) |
| R31 | 17 (`specs/016-marker-spi-jmolecules` FR-015 to FR-017) | Every event and command of a vocabulary other than Saga Forge's that has a link member resolves its aggregate: the link names one, or exactly one known aggregate has the link's identifier type: `"{Type} ({marker}) concerns no known aggregate: {reason}. Name the aggregate on the link member, or give the aggregate its own identifier type"`, where `{reason}` is `no known aggregate has identifier type {IdType}` or `identifier type {IdType} belongs to {A}, {B}` (model rule, `validateAll` only) |
| R32 | 50 (`specs/019-process-metadata` FR-013) | At most one field whose declared type is `SagaMetadata` on a `@Saga` class (optional; recognized by declared type only, like R7 and R11) |
| R33 | 50 (`specs/019-process-metadata` FR-013a) | Each `@CommandHandler` method or constructor declares at most one `SagaMetadata` parameter (host rule, `validateAll` only) |
| R34 | 52 (`specs/022-outbox-failure-policy` FR-007, FR-008) | A `@Command`'s `retry` holds at most one `@RetryPolicy`; one is allowed only with `delivery = OUTBOX`; it passes R19's value checks except the `maxAttempts == 1` defaults rule and the total-backoff limit, since the transport stores the waits as due times (command rule, `validateAll` only) |

| R35 | 55 (`specs/024-stable-message-names` FR-002, FR-006) | A non-empty `name` on `@Saga`, `@Command` or `@DomainEvent` (or a vocabulary's message name) is 1 to 255 characters with no whitespace or control character: `"@Saga class {S} declares an invalid name '{n}' (R35): {reason}"` / `"{Type} declares an invalid name '{n}' (R35): {reason}"` (the saga form also in `validate`) |
| R36 | 55 (`specs/024-stable-message-names` FR-007) | Stable names are unique among the model's commands and events, where a type that declares a name also reserves its own class name, and separately among sagas: `"Message types {A} and {B} share the name '{n}' (R36); give each command and event a unique name"` / `"Sagas {A} and {B} share the name '{n}' (R36); give each saga a unique name"` (model rule, `validateAll` only); vocabularies that name one type must agree (R30: `"{Type} declares different names: '{a}', '{b}'; vocabularies that name a type must agree"`) |

R1 to R11, R19 to R22, R24 to R29, R32 and the saga form of R35 run in `validate(Class<?>)` and, for each passed-in `@Saga` class, in `validateAll`. R12 to R18, R23, R30, R31, R33, R34, the message form of R35 and R36 run only in `validateAll`.

Since `specs/016-marker-spi-jmolecules` the rules about domain types (R4's event parameter, R12 to R18, R23) read roles, identifiers and handlers through `core.spi.model.DomainTypes`, which composes vocabularies of domain markers (`DomainTypeResolver`): Saga Forge's annotations always, first, plus any the host enables (for example `saga-forge-jmolecules`). With Saga Forge's annotations only, every error text is byte-identical to the texts above; with more vocabularies, a text names the marker present (`"Unidentified (jMolecules @AggregateRoot) must declare exactly one jMolecules @Identity member, found 0"`) or lists the accepted markers (`"must be a domain event (@DomainEvent, or jMolecules @DomainEvent / DomainEvent)"`).

```java
package io.github.gkosharovdev.sagaforge.core.scanner;

import io.github.gkosharovdev.sagaforge.core.annotation.*;
import java.lang.reflect.*;
import java.util.*;

public class ReflectiveAnnotationScanner implements AnnotationScanner {

    @Override
    public SagaValidationResult validate(Class<?> sagaClass) {
        Objects.requireNonNull(sagaClass, "sagaClass must not be null");
        List<String> errors = new ArrayList<>();

        validateClassLevel(sagaClass, errors);
        validateSagaIdField(sagaClass, errors);
        validateSagaContextField(sagaClass, errors);
        validateCommandGatewayField(sagaClass, errors);                    // R11
        Map<String, Method> stepMethods = validateSagaSteps(sagaClass, errors);
        validateStepReturnTypes(sagaClass, stepMethods, errors);           // R8
        validateUniqueStepEventTypes(sagaClass, stepMethods, errors);      // R9
        validateNoCommandHandlers(sagaClass, errors);                      // R10
        validateLifecycle(sagaClass, errors);
        validateCompensation(sagaClass, stepMethods, errors);
        validateRetryPolicies(sagaClass, stepMethods, errors);             // R19
        validateStartCompensation(sagaClass, errors);                      // R20
        validateCompensationShape(sagaClass, errors);                      // R21
        validateCompensationTargets(sagaClass, stepMethods, errors);       // R22

        return new SagaValidationResult(sagaClass, errors);
    }

    @Override
    public ValidationReport validateAll(Collection<Class<?>> classes) {
        // Passed-in classes, then @Aggregate/@DomainEvent/@Command types reached from signatures.
        // Per class: @Saga -> validate(type); host -> validateCommandHandlerParameters (R12),
        //   validateLoaders / validateSavers (R17); every model type -> validateIdentifierFields (R14),
        //   validateEventAggregate (R16).
        // Model errors over the passed-in hosts:
        //   validateUniqueCommandHandlers (R13), validateUniqueAggregateMembers for loaders and savers (R18),
        //   validateInstanceHandlerCommandIdentifiers (R15), validateOutboxCommands (R23).
        return new ValidationReport(classResults, modelErrors);
    }

    // Each private method validates one rule group.
    // Implementation details follow the validation rules table above.
}
```

### SPI Interfaces (Contracts Only)

These interfaces define the contracts that storage and event transport modules will implement in future specs. Both `StorageProvider` and `EventDispatcher` follow the same pluggable module pattern: the SPI is defined in `saga-forge-core`, and concrete implementations live in separate modules.

#### StorageProvider
```java
package io.github.gkosharovdev.sagaforge.core.spi;

import java.util.Optional;

/**
 * SPI for durable saga instance persistence.
 * Implementations are provided by storage modules (postgres, mongodb, mysql).
 */
public interface StorageProvider {

    void save(SagaInstance instance);

    Optional<SagaInstance> findById(String sagaId);

    List<SagaInstance> findByAssociation(String associationProperty, String associationValue);

    void delete(String sagaId);
}
```

#### EventDispatcher
```java
package io.github.gkosharovdev.sagaforge.core.spi;

/**
 * SPI for pub/sub event delivery to saga instances.
 *
 * <p>This interface is <strong>transport-agnostic</strong>. It makes no assumptions about
 * whether the event publisher and the target saga instance reside in the same JVM process.
 * Implementations may deliver events in-process (e.g., direct method invocation for
 * single-instance deployments) or across instances via a message broker (e.g., Kafka,
 * RabbitMQ for distributed deployments).</p>
 *
 * <h3>Implementor concerns</h3>
 * <ul>
 *   <li><strong>Serialization</strong>: Distributed implementations must handle serialization
 *       and deserialization of domain event objects for cross-instance transport.</li>
 *   <li><strong>Event routing</strong>: Implementations must route events to the correct saga
 *       instance based on association property correlation, regardless of which application
 *       instance hosts that saga.</li>
 *   <li><strong>Delivery semantics</strong>: Implementations should document their delivery
 *       guarantees (at-least-once, exactly-once). The SPI does not prescribe a specific
 *       delivery semantic — this is a transport-level concern.</li>
 * </ul>
 */
public interface EventDispatcher {

    void dispatch(Object domainEvent);

    void registerSagaType(Class<?> sagaClass);
}
```

#### SagaInstance
```java
package io.github.gkosharovdev.sagaforge.core.spi;

import java.time.Instant;
import java.util.Map;

/**
 * Represents a running saga instance's persisted state.
 *
 * @param sagaId           unique identifier
 * @param sagaType         fully qualified class name of the @Saga class
 * @param state            serialized saga field state
 * @param associations     association property -> value mappings
 * @param status           current lifecycle status
 * @param createdAt        creation timestamp
 * @param lastModifiedAt   last state transition timestamp
 */
public record SagaInstance(
    String sagaId,
    String sagaType,
    Map<String, Object> state,
    Map<String, String> associations,
    SagaStatus status,
    Instant createdAt,
    Instant lastModifiedAt
) {
    public SagaInstance {
        state = Map.copyOf(state);
        associations = Map.copyOf(associations);
    }
}
```

#### SagaStatus
```java
package io.github.gkosharovdev.sagaforge.core.spi;

public enum SagaStatus {
    CREATED,
    RUNNING,
    COMPENSATING,            // compensations running (specs/006-saga-compensation)
    COMPLETED,
    FAILED,
    COMPENSATED,             // terminal: every applicable compensation committed (006)
    COMPENSATION_FAILED      // terminal: a compensation failed; never retried (006; renamed from REQUIRES_INTERVENTION in 011)
}
```

`COMPLETED`, `FAILED`, `COMPENSATED` and `COMPENSATION_FAILED` are terminal. `SagaInstance.compensationTrigger` is
non-null if and only if the status is `COMPENSATING`, `COMPENSATED` or `COMPENSATION_FAILED`
(`specs/006-saga-compensation/data-model.md`).

## Data Models

### Annotation Metadata (Internal to Scanner)

The `ReflectiveAnnotationScanner` builds an internal model during validation. This model is not persisted — it exists only during the validation pass.

```mermaid
classDiagram
    class SagaDefinition {
        +Class~?~ sagaClass
        +Field sagaIdField
        +Method startMethod
        +List~Method~ endMethods
        +Map~String, StepDefinition~ steps
        +Map~String, CompensationDefinition~ compensations
    }

    class StepDefinition {
        +Method method
        +String associationProperty
        +Class~?~ eventType
        +boolean isStart
        +boolean isEnd
    }

    class CompensationDefinition {
        +Method method
        +String forStep
    }

    SagaDefinition "1" --> "*" StepDefinition
    SagaDefinition "1" --> "*" CompensationDefinition
```

This internal model is a natural byproduct of validation. Future specs (saga engine) can reuse it for runtime dispatch, but that's out of scope here.

### SagaInstance Persistence Model

The `SagaInstance` record (defined in the SPI section above) is the persistence contract. Storage providers serialize/deserialize this record. Key fields:

- `sagaId` — the value from the `@SagaId` field, used as the primary key
- `sagaType` — FQCN of the `@Saga` class, used for deserialization
- `state` — a `Map<String, Object>` snapshot of all saga fields (serialized by the engine)
- `associations` — maps `associationProperty` names to their current values, used for event correlation lookups
- `status` — lifecycle state tracked via `SagaStatus` enum
- `createdAt` / `lastModifiedAt` — timestamps for auditing and ordering



## Correctness Properties

*A property is a characteristic or behavior that should hold true across all valid executions of a system — essentially, a formal statement about what the system should do. Properties serve as the bridge between human-readable specifications and machine-verifiable correctness guarantees.*

### Property 1: SagaId cardinality enforcement

*For any* `@Saga`-annotated class, the `AnnotationScanner` shall report a validation error if and only if the class does not contain exactly one `@SagaId`-annotated field of type `String`. Equivalently: for any saga class with zero, or two or more `@SagaId` fields, or a `@SagaId` field of non-`String` type, `validate()` must return a result where `isValid()` is `false` and `errors` contains a message about `@SagaId`.

**Validates: Requirements 2.3, 2.4**

### Property 2: Lifecycle method cardinality enforcement

*For any* `@Saga`-annotated class, the `AnnotationScanner` shall report a validation error if the class does not contain exactly one `@StartSaga`-annotated method or does not contain at least one `@EndSaga`-annotated method. For any saga class violating either cardinality constraint, `validate()` must return `isValid() == false`.

**Validates: Requirements 3.3, 3.4**

### Property 3: Lifecycle annotations require @SagaStep co-occurrence

*For any* method annotated with `@StartSaga` or `@EndSaga` within a `@Saga`-annotated class, if that method is not also annotated with `@SagaStep`, then the `AnnotationScanner` shall report a validation error. Conversely, if all lifecycle-annotated methods also carry `@SagaStep`, this rule produces no errors.

**Validates: Requirements 3.5, 3.6, 3.7**

### Property 4: SagaStep parameter validation

*For any* `@SagaStep`-annotated method within a `@Saga`-annotated class, the `AnnotationScanner` shall report a validation error if the method does not accept exactly one parameter, or if that parameter's type is not annotated with `@DomainEvent`. For any saga class where all `@SagaStep` methods have exactly one `@DomainEvent`-annotated parameter, this rule produces no errors.

**Validates: Requirements 4.4, 4.5, 4.6**

### Property 5: SagaCompensation forStep reference validity

*For any* `@SagaCompensation`-annotated method within a `@Saga`-annotated class, the `AnnotationScanner` shall report a validation error if the `forStep` attribute references a method name that either does not exist in the class or exists but is not annotated with `@SagaStep`. For any saga class where all `@SagaCompensation.forStep` values reference valid `@SagaStep` method names, this rule produces no errors.

**Validates: Requirements 5.4, 5.5**

### Property 6: Valid saga classes pass validation

*For any* `@Saga`-annotated class that satisfies all structural rules (concrete class, exactly one `@SagaId` String field, exactly one `@StartSaga` method, at least one `@EndSaga` method, all lifecycle methods co-annotated with `@SagaStep`, all `@SagaStep` methods with exactly one `@DomainEvent` parameter, all `@SagaCompensation.forStep` referencing valid `@SagaStep` methods), the `AnnotationScanner.validate()` shall return a `SagaValidationResult` where `isValid()` is `true` and `errors` is empty.

**Validates: Requirements 1.3, 2.3, 3.3, 3.4, 3.5, 3.6, 4.4, 5.4, 5.5**

This property still holds for saga classes declaring zero or one `SagaContext`-typed field: the `SagaContext` field is optional (see Property 9), so a class satisfying all of the rules above with zero or one such field is valid.

This property still holds under the rules added by `specs/002-transactional-step-sequence` (Properties 10 to 13), with "structurally valid" extended accordingly: a saga class that also has only `void` `@SagaStep` methods, no two `@SagaStep` methods reacting to the same event type, no `@CommandHandler` method, and zero or one `CommandGateway`-typed field passes `validate()` with no errors, and `validateAll` reports no errors for it either, provided the event types its steps reach also satisfy Properties 16 and 17.

### Property 7: Non-concrete saga classes are rejected

*For any* class annotated with `@Saga` that is an interface or an abstract class, the `AnnotationScanner` shall report a validation error. `validate()` must return `isValid() == false` with an error message indicating the class must be concrete.

**Validates: Requirements 1.4**

### Property 8: SagaValidationResult immutability

*For any* `SagaValidationResult` instance, the `errors` list shall be unmodifiable. Attempting to mutate the list (add, remove, clear) shall throw `UnsupportedOperationException`. This holds regardless of the input list passed to the constructor.

**Validates: Requirements 1.3, 2.3 (general correctness — validation results must be trustworthy and immutable)**

### Property 9: SagaContext field cardinality enforcement

*For any* `@Saga`-annotated class, the `AnnotationScanner` shall report a validation error if and only if the class declares more than one field whose declared type is `io.github.gkosharovdev.sagaforge.core.lifecycle.SagaContext`. The field is recognized by its declared type only (no marker annotation), and it is optional: zero or one such field is valid. Equivalently: for any saga class with two or more `SagaContext`-typed fields, `validate()` must return a result where `isValid()` is `false` and `errors` contains a message about the `SagaContext` field count; for any saga class with zero or one such field, this rule produces no errors.

**Validates: Feature spec `specs/001-core-lifecycle-context` FR-008 (no corresponding requirement in this spec's `requirements.md`)**

Properties 10 to 20 are added by feature spec `specs/002-transactional-step-sequence` (rules R8 to R18). Properties 10 to 13 are saga-class rules checked by both `validate()` and `validateAll()`; Properties 14 to 20 are checked only by `validateAll()`, either per class or as model errors in `ValidationReport.modelErrors()`. Every one of them is reported in the same single pass as all other rules (spec 002 FR-026).

### Property 10: SagaStep methods return void

*For any* `@Saga`-annotated class, the `AnnotationScanner` shall report a validation error for each `@SagaStep`-annotated method whose return type is not `void`, and no error from this rule if every `@SagaStep` method returns `void`. Equivalently: for any saga class with a `@SagaStep` method returning a value, `validate()` must return a result where `isValid()` is `false` and `errors` contains a message naming that method and directing the developer to dispatch commands through the `CommandGateway`.

**Validates: Feature spec `specs/002-transactional-step-sequence` FR-006 (supersedes this spec's Requirement 8.4 and Requirement 11)**

### Property 11: Event type uniqueness per saga

*For any* `@Saga`-annotated class, the `AnnotationScanner` shall report exactly one validation error per event type that is the single parameter type of two or more `@SagaStep`-annotated methods, and no error from this rule if every such parameter type is distinct. The error names the event type and lists the offending method names in ascending lexicographic order; steps that do not have exactly one parameter are not compared (they are reported by Property 4).

**Validates: Feature spec `specs/002-transactional-step-sequence` FR-001**

### Property 12: No command handlers on a saga

*For any* `@Saga`-annotated class, the `AnnotationScanner` shall report a validation error for each declared method annotated with `@CommandHandler`, and no error from this rule if the class declares no such method.

**Validates: Feature spec `specs/002-transactional-step-sequence` FR-010**

### Property 13: CommandGateway field cardinality enforcement

*For any* `@Saga`-annotated class, the `AnnotationScanner` shall report a validation error if and only if the class declares more than one field whose declared type is `io.github.gkosharovdev.sagaforge.core.command.CommandGateway`. The field is recognized by its declared type only (no marker annotation), and it is optional: zero or one such field is valid, and for two or more `errors` contains a message with the field count.

**Validates: Feature spec `specs/002-transactional-step-sequence` FR-007 and research §1**

### Property 14: Exactly one command parameter per handler

*For any* class passed to `validateAll()` that is not a `@Saga` class, the `AnnotationScanner` shall report a validation error in that class's result for each `@CommandHandler`-annotated method or constructor that does not declare exactly one parameter whose type is annotated with `@Command`, and no error from this rule if every handler declares exactly one. Parameters of other types are permitted and not counted.

**Validates: Feature spec `specs/002-transactional-step-sequence` FR-009**

### Property 15: One handler per command type

*For any* set of classes passed to `validateAll()`, the `AnnotationScanner` shall report exactly one model error per `@Command` type handled by two or more `@CommandHandler` methods or constructors across the passed-in non-saga classes, and no error from this rule if every command type has at most one handler. Only handlers with exactly one `@Command` parameter take part (others are reported by Property 14). The error lists the handlers as `{class}.{member}` in ascending lexicographic order.

**Validates: Feature spec `specs/002-transactional-step-sequence` FR-011**

### Property 16: AggregateIdentifier cardinality enforcement

*For any* `@Aggregate` or `@DomainEvent` type validated by `validateAll()` (passed in or reached from a step, handler, loader, or saver signature), the `AnnotationScanner` shall report a validation error if and only if the type does not declare exactly one `@AggregateIdentifier` field; *for any* `@Command` type so validated, it shall report a validation error if and only if the type declares more than one. Only declared fields count; record components count through their backing field.

**Validates: Feature spec `specs/002-transactional-step-sequence` FR-014**

*Restated by `specs/016-marker-spi-jmolecules`*: under any enabled vocabulary, every aggregate has exactly one identifier member, every domain event exactly one link member and every command at most one, counting distinct members across vocabularies (a member marked by two vocabularies counts once). A type whose vocabularies disagree about its identifiers is reported by R30 instead (tests: `ValidateAllTest`, `VocabularyRulesTest`, `JMoleculesScannerRulesTest`).

### Property 17: DomainEvent names an aggregate

*For any* `@DomainEvent` type validated by `validateAll()`, the `AnnotationScanner` shall report a validation error if and only if the class named by `@DomainEvent.aggregate()` is not annotated with `@Aggregate`.

**Validates: Feature spec `specs/002-transactional-step-sequence` FR-014**

*Restated by `specs/016-marker-spi-jmolecules`*: every domain event, under any aggregate marker or link, concerns exactly one type that has an aggregate role: a link that names an aggregate names a type with that role (this property's error), and a link that names none resolves by its identifier type to exactly one known aggregate (R31).

### Property 18: Commands of aggregate instance handlers declare an identifier

*For any* passed-in `@Aggregate` class with a non-static `@CommandHandler` method declaring exactly one `@Command` parameter, the `AnnotationScanner` shall report a model error if and only if that command type declares no `@AggregateIdentifier` field. Constructors and static factory methods (creation handlers) and service-class handlers are not subject to this rule; a command with several identifiers is reported by Property 16 instead.

**Validates: Feature spec `specs/002-transactional-step-sequence` FR-014 (and FR-013: the identifier is how the target aggregate is loaded)**

### Property 19: AggregateLoader and AggregateSaver shape

*For any* class passed to `validateAll()` that is not a `@Saga` class, the `AnnotationScanner` shall report a validation error for each `@AggregateLoader` method that does not take exactly one parameter or does not return an `@Aggregate`-annotated type, and for each `@AggregateSaver` method that does not take exactly one parameter whose type is annotated with `@Aggregate`. Well-formed loaders and savers produce no error from this rule.

**Validates: Feature spec `specs/002-transactional-step-sequence` FR-013**

### Property 20: One loader and one saver per aggregate type

*For any* set of classes passed to `validateAll()`, the `AnnotationScanner` shall report exactly one model error per aggregate type returned by two or more well-formed `@AggregateLoader` methods, and exactly one per aggregate type taken by two or more well-formed `@AggregateSaver` methods, across the passed-in non-saga classes; no error from this rule if each aggregate type has at most one of each. Malformed members do not take part (they are reported by Property 19). The error lists the members as `{class}.{method}` in ascending lexicographic order.

**Validates: Feature spec `specs/002-transactional-step-sequence` FR-014**

### Property 21: Loader availability at engine start

*For any* registered `@Aggregate` class with a non-static `@CommandHandler` method, `SagaRuntime.start()` shall report an engine error naming that aggregate if and only if no registered class declares an `@AggregateLoader` for it and no registered `AggregateResolver` supports it.

**Validates: Feature spec `specs/004-saga-engine` FR-035** (test: `StartupChecksPropertyTest`)

### Property 22: Handler parameter resolvability at engine start

*For any* parameter of a registered `@CommandHandler` method or constructor other than its `@Command` parameter, `SagaRuntime.start()` shall report an engine error naming the handler and the parameter (`#<position> <SimpleType>`) if and only if no registered `HandlerParameterResolver` supports it.

**Validates: Feature spec `specs/004-saga-engine` FR-019, FR-035** (test: `StartupChecksPropertyTest`)

### Property 23: Saga instantiability at engine start

*For any* registered `@Saga` class, `SagaRuntime.start()` shall report an engine error naming it if and only if a `SagaObjectProvider` is registered and does not support it, or none is registered and the class declares no no-argument constructor.

**Validates: Feature spec `specs/004-saga-engine` FR-035** (test: `StartupChecksPropertyTest`)

### Property 24: Single-pass startup

*For any* registered model and plug-ins, the `StartupReport` thrown by `SagaRuntime.start()` shall contain every `validateAll` error and every error of Properties 21 to 23 at once, and an engine whose report holds any error shall accept zero events, commands and publications.

**Validates: Feature spec `specs/004-saga-engine` FR-034, FR-036, SC-006** (test: `StartupChecksPropertyTest`)

### Property 25: In-process duplicate start

*For any* number of start events with the same saga type and association value handled concurrently by one engine while no active instance has that value, exactly one result shall have `started = true` and every other shall be `DUPLICATE_START` with no saga id.

**Validates: Feature spec `specs/004-saga-engine` FR-027, SC-012** (test: `ConcurrentDuplicateStartTest`)

### Property 26: Outbox obligations

*For any* committed unit of work with buffered events, the `Outbox` (called `EventHandoff` before `specs/007-in-memory-transport`) shall receive exactly those events, once, in recording order, under a `unitOfWorkId` no other unit of work has, with saga type and saga id present if and only if the unit of work is saga-scoped; *for any* rolled-back unit of work it shall receive nothing (with `IN_TRANSACTION` timing, nothing that survives the rollback). Since `specs/008-spring-boot-starter` the batch also carries `recordedEvents`: every event recorded in the unit of work, in recording order, a superset of `events` (it includes events a step of the owning instance ran in process). The `Outbox` receives a batch whenever `events` or `commands` is non-empty, and also when only `recordedEvents` is non-empty if it reports `observesRecordedEvents()`.

**Validates: Feature spec `specs/004-saga-engine` FR-029, FR-030, SC-005, SC-011** (test: `OutboxObligationsPropertyTest`)

### Property 27: Lifecycle history order

*For any* engine-driven saga instance, its persisted lifecycle entries shall be `CREATED`, then for each committed unit of work its `STEP_COMPLETED` entries in completion order followed by `COMPLETED` if that unit of work ended the saga, then `FAILED` if the saga failed; no entry of a rolled-back unit of work shall be persisted. Since `specs/006-saga-compensation`, a compensating instance's entries continue with `COMPENSATION_STARTED`, one `STEP_COMPENSATED` per compensation committed in reverse completion order, and finally either `COMPENSATED` or `COMPENSATION_FAILED` (since `specs/011-saga-outcome-events` the one terminal entry of a failed compensation; before, a separate `REQUIRES_INTERVENTION` entry followed it).

**Validates: Feature spec `specs/004-saga-engine` FR-033, SC-010** (test: `LifecycleHistoryPropertyTest`)

### Property 28: Serialized units of work per instance

*For any* two units of work of one saga instance, run by one engine or by two engines over shared stores, their step executions shall never overlap, and a write-time `SagaConcurrencyConflictException` shall never produce a `FAILED` write.

**Validates: Feature spec `specs/004-saga-engine` FR-025, FR-026, SC-003** (tests: `ConcurrentUnitsOfWorkTest`, `ConcurrencyConflictTest`)

### Property 29: RetryPolicy values validity

*For any* `@SagaStep` method of a `@Saga` class, the `AnnotationScanner` shall report one validation error for each violated rule of R19 on its `retry` policy, and no R19 error for a policy that satisfies all of them (including the default `@RetryPolicy`). R19 constrains the policy's values only; which failures it retries follows Property 52, where the policy's `retryOn` comes after the configured failure classifiers and the markers (`specs/022-outbox-failure-policy`).

**Validates: Feature spec `specs/005-step-retry` FR-011, FR-012** (test: `RetryPolicyValidationTest`, including the property `retryPolicyValidity`)

### Property 30: StartCompensation placement

*For any* `@Saga` class, the `AnnotationScanner` shall report one error for each `@StartCompensation` method that lacks `@SagaStep`, and one for each that also carries `@StartSaga` or `@EndSaga`, and no R20 error otherwise.

**Validates: Feature spec `specs/006-saga-compensation` FR-001, FR-001a** (test: `StartCompensationValidationTest`, including the property `startCompensationPlacement`)

### Property 31: Compensation method shape

*For any* `@SagaCompensation` method of a `@Saga` class, the `AnnotationScanner` shall report one error if it does not return `void`, one if it declares any parameters other than a single `CompensationTrigger`, and one if it is also a `@SagaStep`, and no R21 error otherwise.

**Validates: Feature spec `specs/006-saga-compensation` FR-009, FR-010** (test: `CompensationValidationTest`, including the property `compensationShape`)

### Property 32: One compensation per step

*For any* `@Saga` class, the `AnnotationScanner` shall report one error for each step targeted by more than one `@SagaCompensation`, and one for each `@SagaCompensation` targeting a `@StartCompensation` step.

**Validates: Feature spec `specs/006-saga-compensation` FR-008** (test: `CompensationValidationTest`)

### Property 33: Compensation selection and order

*For any* engine-driven saga instance that enters compensation, the compensations run shall be exactly those declared for its `COMPLETED` steps other than the triggering `@StartCompensation` step, in decreasing order of completion; a step whose unit of work rolled back shall never be compensated, and a completed step without a compensation shall be recorded `NOTHING_TO_COMPENSATE`.

**Validates: Feature spec `specs/006-saga-compensation` FR-005, FR-007, SC-002** (test: `CompensationSelectionPropertyTest`)

### Property 34: Each compensation at most once

*For any* engine-driven saga instance and any point at which the process stops during compensation, handling a later event for the instance shall commit each remaining compensation exactly once and never run an already committed compensation again (a compensation whose own unit of work the stop rolled back runs again, with the same command identities).

**Validates: Feature spec `specs/006-saga-compensation` FR-004, FR-012, SC-003** (tests: `CompensationResumePropertyTest`, `CompensationFaultInjectionTest`)

### Property 35: Outbox commands

*For any* `@Command(delivery = OUTBOX)` command sent through the `CommandGateway` inside a unit of work, its handler shall not run before that unit of work commits, shall never run if it rolls back (the command reaches the `Outbox` only with a committed batch), and, when run through `CommandReceiver`, shall receive the `CommandId` assigned at send time; a step re-run after a retry or redelivery shall not store the same command again.

**Validates: Feature spec `specs/007-in-memory-transport` FR-010 to FR-012** (tests: `OutboxCommandPropertyTest`, `OutboxCommandTest`)

### Property 36: Command interception

*For any* command the engine handles (sent from a step or a compensation, sent outside a unit of work, or delivered through `CommandReceiver`), the registered `CommandInterceptor` shall be invoked exactly once per handling, on the handling thread, inside the unit of work's transaction and with the command's `CommandId` bound; a command skipped because its identity already committed, and an outbox command at the time it is stored, shall not be handed to it. An exception it throws shall be handled as the handler's exception, returning without `proceed()` shall complete the command as handled, and an interceptor that only proceeds shall be indistinguishable from no interceptor (same handling outcomes, stored instances and handled-command identities).

**Validates: Feature spec `specs/009-saga-test-fixture` FR-002, FR-008, FR-011; contracts/command-interceptor.md** (tests: `CommandInterceptorPropertyTest`, `CommandInterceptorTest`)

### Property 37: Telemetry

*For any* scenario, the runtime and the in-memory transport start and end their OpenTelemetry spans in matched, properly nested pairs (every exported span ended, every parent an exported span of the same trace or the caller's), Saga Forge's own instrumentation failing (a throwing `toString`, a throwing tracer) changes no outcome, and with `OpenTelemetry.noop()` the runtime is indistinguishable from one built without telemetry (same handling outcomes, stored instances, handled-command identities and log lines).

**Validates: Feature spec `specs/010-otel-observability` FR-003, FR-011, FR-012, SC-004, SC-007; contracts/instrumentation.md** (tests: `TelemetryParityPropertyTest`, `FaultyInstrumentationTest`, `DiagnosticsCorrelationTest`)

### Property 38: Outcome events

*For any* terminal transition the runtime writes (`COMPLETED`, `FAILED`, `COMPENSATED`, `COMPENSATION_FAILED`), exactly one outcome event of the matching kind (`SagaCompleted`, `SagaFailed` in phase `STEP`, `SagaCompensated`, `SagaFailed` in phase `COMPENSATION`) is part of that write's outgoing batch, last in its `events` and `recordedEvents`; there is none when the write rolls back or records nothing, and none for a non-terminal write. Its identity is `sagaId:status` for a terminal write in compensation round 0 and `sagaId:status:r<round>` after an operator resumed the compensation (`specs/015-saga-operations` FR-018), so every outcome event of one instance has an id of its own; it carries no failure message, `SagaContext` value or saga field. With `outcomeEvents(false)` no batch carries one.

**Validates: Feature spec `specs/011-saga-outcome-events` FR-001 to FR-016, SC-001, SC-002, SC-006** (tests: `OutcomeEventsTest`, `OutcomeEventsPropertyTest`, `EngineSagaLifecycleTest`; the per-round id: `SagaRepairTest` RC1/RC3, `OrderProcessingSagaOperationsFixtureTest`)

### Property 39: Outbox command failure feedback

*For any* `@Command(delivery = OUTBOX)` command sent by a step of an instance that is `CREATED` or `RUNNING` with at least one completed step, a transport that gives up on it (`FINAL` at once, or `EXHAUSTED` after its own `maxAttempts`) reports it once through `CommandReceiver.receiveFailure`, and the instance starts compensation exactly once: one unit of work records a `CompensationTrigger` of kind `COMMAND_FAILED` naming the sending step and the command type, with the classification, cause type and attempts and no failure message, and sets the message aside in that unit of work's transaction; every completed step with a compensation, the sender included, is then compensated, most recently completed first, and the instance ends with one `SagaCompensated` (or `SagaFailed` in phase `COMPENSATION`) whose `OutcomeTrigger` carries the same kind and command type. A report for a command a compensation sent, while the instance is `COMPENSATING` and that compensation `COMPENSATED`, records that compensation as `FAILED` and ends the instance `COMPENSATION_FAILED`. Any other report (instance missing, terminal, already `COMPENSATING` for a step-sent command, an unknown sender) changes no saga state and only sets the message aside, with the diagnostic `saga.command.failure.ignored`. A command sent outside a saga, or one that fails `TRANSIENT`/`UNCLASSIFIED` before `maxAttempts`, is never reported. A rolled-back reaction leaves the message for redelivery, and a redelivered report after the reaction committed is ignored.

**Validates: Feature spec `specs/012-outbox-command-failure-feedback` FR-001 to FR-016, SC-001 to SC-004** (tests: `CommandFailureCompensationTest`, `IgnoredCommandFailureTest`, `CompensationCommandFailureTest`, `CompensationFaultInjectionTest`, `CommandFailureFeedbackTest`, `TransportAcceptanceSuite`, `OutboxCommandFailureParityTest`)

### Property 40: Deadline model well-formedness

*For any* `@Saga` class that passes validation, every deadline it starts (`@StartDeadline`) has a unique non-blank name, exactly one duration source (a fixed, non-negative ISO-8601 duration or `${key[:default]}`, or a `SagaContext` attribute), and exactly one `@DeadlineExpired` `@SagaStep` that takes no parameter or one `DeadlineReached`, has no `associationProperty` and is not `@StartSaga`. Properties 10 (step parameter is a `@DomainEvent`) and 11 (one step per event type) apply to the steps without `@DeadlineExpired`; timeout steps are unique per deadline name instead.

**Validates: Feature spec `specs/017-saga-deadlines` FR-009, FR-010, FR-017** (tests: `DeadlineValidationTest`)

### Property 41: Deadline cancellation

*For any* committed unit of work *u* of an instance *i* and any deadline *d* open on *i* before *u*: if a step named in *d*'s `cancelledBy` completed in *u*, *d* was started again in *u*, *d*'s timeout step ran in *u*, or *u* moves *i* out of `RUNNING` (completion, compensation start, the `FAILED` write, a compensation command's failure), then *d* is not open on *i* after *u*, and *d*'s stored message is `CANCELLED` in *u*'s transaction unless it was leased at that moment. No step that leaves `RUNNING` starts a deadline (R29).

**Validates: Feature spec `specs/017-saga-deadlines` FR-012, FR-014** (tests: `DeadlinePlanTest`, `DeadlineCancellationTest`, `DeadlineExpiryTest`)

### Property 42: Deadline fires at most once and only while RUNNING

*For any* delivered `DeadlineReached` for deadline *d* of instance *i*, the `@DeadlineExpired` step for *d* runs only in a unit of work that, under the instance lock, finds *i* `RUNNING` with *d* open under the delivered `deadlineId`; that unit of work closes *d*, so each `deadlineId` has at most one committed timeout step. Any other delivery (instance missing or not `RUNNING`, *d* cancelled, expired or replaced) writes nothing and is reported `IGNORED` with the diagnostic `saga.deadline.ignored`. A `@StartCompensation` timeout step records a `CompensationTrigger` of kind `DEADLINE_EXPIRED` with the deadline name, carried by the outcome event's `OutcomeTrigger`.

**Validates: Feature spec `specs/017-saga-deadlines` FR-011, FR-013, FR-015, SC-001, SC-002** (tests: `DeadlineExpiryTest`, `DeadlineIgnoredTest`, `DeadlineInterleavingPropertyTest`)

### Property 43: Not before due

*For any* message stored with a `notBefore` (a deadline or a scheduled command), no lease returns it before `notBefore` by the leasing clock; once due it is leasable like any message, it never holds back another message (it has no ordering key), and a `CANCELLED` message is never leased again.

**Validates: Feature spec `specs/017-saga-deadlines` FR-001 to FR-005, SC-003** (tests: `MessageStoreContract` scheduling cases on the in-memory and Postgres stores)

### Property 44: Operator transitions

*For any* instance and `OperatorRequest`, `resumeCompensation` applies only to `COMPENSATION_FAILED` or `COMPENSATING`, `compensate` only to `CREATED`, `RUNNING` or `FAILED`, and `markResolved` only to an unresolved `FAILED` or `COMPENSATION_FAILED`; any other status, an unknown id or an earlier resolution yields `RepairResult.NotApplied` (`WRONG_STATUS`, `NOT_FOUND`, `ALREADY_RESOLVED`) and changes nothing. An applied repair is admitted under the instance's lock against a fresh read, writes one lifecycle entry carrying the request (`COMPENSATION_RESUMED`, `COMPENSATION_STARTED`, `RESOLVED`), and moves the instance only along: resume → `COMPENSATING` with `compensationRound` + 1 and its failed compensations reset to `NOT_ATTEMPTED`; compensate → `COMPENSATING` with an `OPERATOR_REQUEST` trigger; resolve → the same status with a `SagaResolution`. A repair whose unit of work rolls back leaves the instance as it was.

**Validates: Feature spec `specs/015-saga-operations` FR-012 to FR-020** (tests: `SagaRepairTest` RC1 to RC3, RC5 to RC7, CP1, CP2, CP5, CP6, MR1 to MR3, R2 to R5; `ParcelRepairTest` RC4, CP5; `OperationsFixtureTest`)

### Property 45: A compensation runs at most once per round

*For any* instance, within one compensation round each completed step's compensation runs at most once to a commit, however many repairs and recovery sweeps, on however many application instances, act on it at once: concurrent repairs of one instance yield one `Applied` and otherwise `NotApplied`, and a sweep that finds an instance another repair or sweep already moved on skips it. A compensation already `COMPENSATED` in an earlier round does not run again on a resume.

**Validates: Feature spec `specs/015-saga-operations` FR-012, FR-020, FR-024 to FR-027** (tests: `OperationsConcurrencyAndTelemetryTest` R6, SW3; `SagaRecoveryTest` SW1, SW2, SW4, SW6 to SW9; `OperationsAcceptanceTest` SW5 on Postgres with two application instances)

### Property 46: An adopted start never creates a second instance

*For any* start event whose correlation matches an instance that is still `CREATED` with no completed step (a stranded start), the runtime runs the start step on that instance under its lock, after a fresh read, and records `START_RECOVERED`; it never creates a second instance for that correlation. A sweep with `AbandonedStartPolicy.REPORT` leaves such an instance `CREATED`; with `FAIL` it ends it `FAILED`, after which the start event is a duplicate.

**Validates: Feature spec `specs/015-saga-operations` FR-021, FR-028 to FR-030** (tests: `SagaRecoveryTest` ST1, ST3, SW6 to SW8)

### Property 47: A recorded event reaches every other saga type with a step for it

*For any* committed unit of work of instance X of saga type A that records an event E, and *for every* registered saga type B ≠ A with a step for E's exact class: E is handed to the outbox with X as its source, even when a step of X ran E in process, and B reacts to E once per delivery of the stored message (at least once). X's step for E runs at most once: a delivery that names X as its source gives X no result when X's step for E is `COMPLETED`; any other instance, and X when that step has not completed, is handled as without a source. *For any* rolled-back unit of work, no saga type reacts to E through it. An event no other saga type has a step for is handed on only if no step of X ran it, as before.

**Validates: Feature spec `specs/014-publish-once` FR-015 to FR-019, D7** (tests: `RecordedEventFanOutTest` including its jqwik property, `EventRouterSourceTest`, `TransportAcceptanceSuite.recordedEventFansOut`, `RecordedEventFanOutFixtureTest`)

### Property 48: Vocabularies are equivalent

*For any* model *M* marked with Saga Forge's annotations and any model *M'* obtained by replacing each domain marker (aggregate, identifier, domain event, command, command handler) with an enabled vocabulary's equivalent (same roles, identifiers, links and aggregates), the runtimes over *M* and *M'* give, *for any* sequence of delivered events, the same handling results, step records, statuses, outcomes, dispatched events and outcome events, and the in-memory transport the same ordering keys. A type given two roles, by one vocabulary or by two, or identifier members that differ between vocabularies, is reported by R30.

**Validates: Feature spec `specs/016-marker-spi-jmolecules` FR-001 to FR-011, SC-007** (tests: `VocabularyEquivalencePropertyTest`, `ThirdVocabularyTest`, `JMoleculesCanonicalSagaTest`, `OrderingKeysTest`; validation of generated invalid variants against both vocabularies is not property-tested, `.specify/memory/memory.md` G-016-08)

### Property 49: Harvested events behave as recorded events

*For any* aggregate command handler (instance method, constructor or static factory) that leaves events *e1..en* on its aggregate, with a registered `AggregateEventSource` supporting the aggregate's class, the unit of work's recorded events, in-process continuations, outbox contents and fan-out (Property 47) equal those of the same handler calling `DomainEvents.record(e1..en)` as its last statements. Only the first supporting source is asked, after the handler returned and before the aggregate is saved; service handlers are never harvested; an object that is not a domain event fails the unit of work; events of a rolled-back attempt are never delivered.

**Validates: Feature spec `specs/016-marker-spi-jmolecules` FR-020 to FR-026** (tests: `HarvestPropertyTest`, `HarvestedEventsTest`, `HarvestParityTest`, `HarvestWithSpringDataTest`)

### Property 50: Process metadata is visible where it is promised

*For any* model and any delivery: (a) the scanner reports an error for a `@Saga` class with more than one field of declared type `SagaMetadata` (R32) and for a `@CommandHandler` method or constructor with more than one `SagaMetadata` parameter (R33), and no error from these rules otherwise; (b) every saga object a unit of work creates for an instance has its `SagaMetadata` field, if declared, equal to the instance's metadata, which is the metadata of the delivery that created the instance and never changes; (c) a `SagaMetadata` handler parameter equals the metadata of the unit of work that handles the command: the sending instance's for an in-transaction command, the command message's for an outbox command, the capture of the producing thread for a command sent outside any saga; (d) every message in a unit of work's `OutgoingMessages` carries that unit of work's metadata, and outcome events carry it on their message only, their payload unchanged (Property 38 unchanged).

**Validates: Feature spec `specs/019-process-metadata` FR-006 to FR-013b, FR-018** (tests: `SagaMetadataValidationTest`, `MetadataProperty50Test`, `MetadataPropagationTest`)

### Property 51: A keyed command is stored once while retained

*For any* command type *T* and idempotency key *k*, and any sequence of `send(c, k)` and `schedule(c, at, k)` calls with commands of type *T*, sequential or concurrent, in any units of work that commit: the message store holds at most one message with id `CommandId.keyed(T, k).value()` while that message is retained, its handler runs at most once per delivery that consumes it, and every handling sees a `CommandId` whose `value()` is `CommandId.keyed(T, k).value()`. Repeats store nothing and are reported (`saga.command.duplicate`), never as a failure of the sender. An immediate (`IN_UNIT_OF_WORK`) keyed command stores no message: it runs once per unit of work, with the keyed identity.

**Validates: Feature spec `specs/021-sender-command-identity` FR-001 to FR-012** (tests: `KeyedCommandProperty51Test`, `MessageStoreContract` A1 to A9 and R1 to R6, `KeyedCommandGatewayTest`, `KeyedCommandTransportTest`, `KeyedCommandFixtureTest`)

### Property 52: One failure classification, shared by steps and the relay

*For any* failure *f* (a cause chain, possibly cyclic), ordered failure classifiers *C*, and retryable types *R* (a step's `@RetryPolicy.retryOn`, or an outbox command budget's `retryOn`): the classification is `UNCLASSIFIED` if *f* is an `Error`; otherwise the verdict of the first classifier in *C* that gives one; otherwise `FINAL` or `TRANSIENT` by the first `FinalFailure`/`TransientFailure` marker in the chain; otherwise `TRANSIENT` if an element of the chain is an instance of a type in *R*; otherwise `UNCLASSIFIED`. A classifier that throws an `Exception` is skipped and reported. The runtime (steps and compensations) and the outbox relay use the same `FailureClassifiers` composition and reach the same classification for the same *f* and *R*; with no classifiers the result equals the marker walk of `specs/005-step-retry` and `specs/012-outbox-command-failure-feedback`. The recorded cause chain lists the chain's types from the outermost (at most 16) and the deciding type. An outbox command with its own budget (R34, or the per-type property) is retried by that budget instead of the transport's global settings; a `TRANSIENT` or `UNCLASSIFIED` failure is retried until the budget's `maxAttempts`, then `EXHAUSTED`; a `FINAL` one is set aside at once.

**Validates: Feature spec `specs/022-outbox-failure-policy` FR-001 to FR-012** (tests: `ClassificationPrecedenceProperty`, `FailureClassifiersParityProperty`, `FailureClassifiersTest`, `StepClassificationTest`, `RelayClassificationTest`, `CommandRetryRuleTest`, `CommandRetryBudgetAcceptanceTest`, `FixtureFailurePolicyParityTest`)

### Property 53: A non-saga outbox command given up on is announced exactly once

*For any* outbox command the relay gives up on (`FINAL` or `EXHAUSTED`, including an unreadable payload), with the runtime's `commandFailedEvents` on: if the command was sent outside any saga, exactly one `CommandFailed` event is stored, in the same transaction that sets the command aside, with `eventId` `<commandId>:FAILED`, the command's id (keyed when sent with an `IdempotencyKey`), type, classification, cause chain and attempts, and no payload or metadata; it is delivered to no saga. A failing report is retried and still yields one event. If the command was sent by a saga, no `CommandFailed` is stored (the saga's own reaction, Property 39, applies). With `commandFailedEvents` off, none is stored and the command is still set aside.

**Validates: Feature spec `specs/022-outbox-failure-policy` FR-013 to FR-016, FR-023** (tests: `CommandFailedExactlyOnceProperty`, `CommandFailedAcceptanceTest`, `CommandFailedPostgresContainerTest`, `TransportAcceptanceSuite` "022" case, `FixtureFailurePolicyTest`, `TestModeFailurePolicyTest`)

### Property 54: Operator writes on set-aside messages

*For any* set-aside message and any interleaving of operator redeliveries and discards, deliveries, restarts and keyed appends: (a) at most one operator write applies per set-aside episode, concurrent writes included; (b) a discarded message is never delivered, and a keyed append with its id stores nothing; (c) an operator redelivery of a saga-scoped command applies only when the stored sender reaction is `IGNORED` (or the command is not saga-scoped): a command whose sending instance reacted (`SENDER_REACTED`) or whose reaction was not recorded is refused, and the reaction stored with a set-aside is never downgraded from `SENDER_REACTED`; (d) every applied write leaves the operator, the reason and the time readable on the message until retention removes it, and a refused write changes nothing.

**Validates: Feature spec `specs/023-message-operations` FR-001 to FR-012** (tests: `MessageStoreContract` M1 to M12 on the in-memory and Postgres stores, `PostgresMessageStoreContainerTest` concurrent redelivery, `TransportAcceptanceSuite` "023" cases, `CommandFailureReactionTest`, `MessageOperationsTest`, `SagaMessagesEndpointTest`, `MessageOperationsFixtureTest`, `OutboxCommandFailureParityTest`, `SagaMessagesEndpointWebContainerTest`)

### Property 55: Stable names keep stored identities

*For any* command, event or saga type: (a) without a declared `name`, every stored type value and every computed command identity (`CommandId.of`, `CommandId.keyed`, `ScheduledCommandId.of`) equals the one computed before 024, from the fully qualified class name; (b) with a declared `name`, they are computed from the name, so a type moved or renamed with its old class name as its `name` computes the same ids, reads every message stored under the old class as the new class, cancels, reschedules and deduplicates against the old rows, and resumes saga instances stored under the old saga type; (c) a stored payload type resolves to the type that declares it as its name, else to the class with that name; one that resolves to neither makes the message unreadable (set aside), never a crash; (d) two types answering to one name fail validation (R36).

**Validates: Feature spec `specs/024-stable-message-names` FR-001 to FR-012** (tests: `StableCommandNameTest`, `MessageTypesTest`, `StableNameRulesTest`, `StableSagaNameTest`, `MovedCommandPostgresContainerTest`, `JMoleculesEventNamesTest`)

### Property 56: Association routing and outcome associations

*For any* saga instance, non-start step and event: (a) the step continues the instance if and only if the instance's associations hold the step's `associationProperty` with the event's value for it, with no fallback to another property; an instance's associations are its start association plus every one a step added with `SagaContext.associateWith(property, value)`; (b) an instance holds one value per property: associating the value it holds is a no-op, another value fails the step with `IllegalStateException`, and none is ever removed; (c) an added association is stored with the step's unit of work and discarded with its rollback, except that the write recording that unit of work's failure (`FAILED`, or the start of compensation) keeps the associations the failed attempt added, never replacing a value the stored instance holds; a `NOT_HANDLED` unit of work keeps none; (d) an event recorded in process sees an association added earlier in the same unit of work; (e) `associateWith` in a `@SagaCompensation` fails it with `IllegalStateException`; (f) every outcome event carries the instance's full association map at its terminal write.

**Validates: Feature spec `specs/025-additional-associations` FR-001 to FR-012** (tests: `EngineSagaLifecycleAssociationsTest`, `EngineSagaContextTest`, `AssociateWithTest`, `AssociationRoutingTest`, `AssociationFailureTest`, `AssociationsFixtureTest`, `FixtureParityTest`, `AssociationsPostgresContainerTest`)

### Note: `.kiro/specs/saga-context-lifecycle/design.md` and the engine (004)

None of that document's Properties 1 to 12 applies to the engine as written: they describe `getProperty`, `registerProperty` and `setContext`, which do not exist (`.specify/memory/memory.md` G-002-05). Its "Engine-Level Error Handling" rule (clear the context in a `finally`) is honored by `DomainEventScope.runWith`, which restores the previous binding however the work ends. That document is left unchanged (AGENTS.md). Properties 1 to 20 above are unchanged: the engine adds no annotation and no scanner rule. `specs/005-step-retry` adds the `@SagaStep.retry` attribute, rule R19 and Property 29, and leaves Properties 1 to 28 unchanged. `specs/006-saga-compensation` adds `@StartCompensation`, rules R20 to R22 and Properties 30 to 34, extends Property 27 with the compensation entries, and leaves Properties 1 to 26, 28 and 29 unchanged. `specs/007-in-memory-transport` adds `@Command.delivery` (`CommandDelivery`), rule R23 and Property 35, renames the handoff SPI to `Outbox` (Property 26's wording follows), and leaves Properties 1 to 34 otherwise unchanged. `specs/008-spring-boot-starter` extends Property 26 with `recordedEvents` and changes no annotation, rule or other property. `specs/009-saga-test-fixture` adds the `CommandInterceptor` SPI and Property 36 and changes no annotation, rule or other property. `specs/010-otel-observability` adds OpenTelemetry instrumentation to the runtime and the in-memory transport and Property 37, and changes no annotation, rule or other property. `specs/011-saga-outcome-events` adds Property 38 (outcome events, framework events that are not `@DomainEvent`s, so the existing "Non-@DomainEvent param" rule rejects a step that takes one), renames `REQUIRES_INTERVENTION` to `COMPENSATION_FAILED` in Properties 27 and 30 to 34 (Property 27's entry list drops the `REQUIRES_INTERVENTION` kind), and changes no annotation or scanner rule `specs/012-outbox-command-failure-feedback` adds Property 39 and the `COMMAND_FAILED` compensation trigger kind (an outbox command the saga sent failed for good; the trigger and `OutcomeTrigger` gain a `commandType`), and changes no annotation, scanner rule or other property. `specs/015-saga-operations` adds Properties 44 to 46 (operator repairs, recovery sweeps and stranded-start adoption), revises Property 38's outcome-event identity per compensation round, and changes no annotation or scanner rule. `specs/014-publish-once` adds Property 47 (a recorded event its own instance ran in process also reaches other saga types; delivery names its source instance through `EventReceiver.receive(event, sourceSagaId)`), and changes no annotation, scanner rule or other property. `specs/016-marker-spi-jmolecules` reads domain types through vocabularies of markers (`DomainTypes`), adds rules R30 and R31 and Properties 48 and 49, restates Properties 16 and 17 for any vocabulary, keeps every built-in error text, and changes no annotation. `specs/019-process-metadata` adds process metadata (`SagaMetadata`, read through an optional saga field and a handler parameter), rules R32 and R33 and Property 50, and changes no annotation or other property. `specs/021-sender-command-identity` adds keyed commands (`IdempotencyKey`, `CommandGateway.send(command, key)`, `schedule(command, at, key)` and `reschedule`) and Property 51, and changes no annotation, scanner rule or other property. `specs/022-outbox-failure-policy` adds failure classifiers ahead of the markers, the `@Command.retry` attribute, rule R34 and Properties 52 and 53 (`CommandFailed` for a non-saga outbox command given up on), revises R19 and Property 29 to defer to Property 52, and changes no other property. `specs/023-message-operations` adds operator redelivery and discard of set-aside messages (`MessageOperations`, the sender's stored `CommandFailureReaction`) and Property 54, and changes no annotation, scanner rule or other property. `specs/024-stable-message-names` adds `name` to `@Command`, `@DomainEvent` and `@Saga`, rules R35 and R36 and Property 55. `specs/025-additional-associations` adds `SagaContext.associateWith(property, value)` (abstract; one value per property; associations follow the step's unit of work, unlike the context's business values, which are write-through) and Property 56, and changes no annotation, scanner rule or other property; the `saga-context-lifecycle` document stays unchanged.

## Error Handling

### Scanner Validation Errors

The `ReflectiveAnnotationScanner` collects all validation errors for a saga class in a single pass rather than failing on the first error. This gives developers a complete picture of what needs fixing. `validateAll` extends the same single pass to a whole model: per-class errors go into each class's `SagaValidationResult`, and cross-class errors (marked "model error" below) go into `ValidationReport.modelErrors()`.

**Error categories and messages:**

| Error Category | Condition | Error Message Pattern |
|---|---|---|
| Non-concrete class | `@Saga` on interface/abstract class | `"@Saga class {className} must be a concrete class, not an interface or abstract class"` |
| Missing @SagaId | Zero `@SagaId` fields | `"@Saga class {className} must declare exactly one @SagaId field, found 0"` |
| Multiple @SagaId | >1 `@SagaId` fields | `"@Saga class {className} must declare exactly one @SagaId field, found {count}"` |
| Wrong @SagaId type | `@SagaId` field not `String` | `"@SagaId field {fieldName} in {className} must be of type String"` |
| Multiple SagaContext | >1 fields of declared type `SagaContext` | `"@Saga class {className} must declare at most one SagaContext field, found {count}"` |
| Missing @StartSaga | Zero `@StartSaga` methods | `"@Saga class {className} must declare exactly one @StartSaga method, found 0"` |
| Multiple @StartSaga | >1 `@StartSaga` methods | `"@Saga class {className} must declare exactly one @StartSaga method, found {count}"` |
| Missing @EndSaga | Zero `@EndSaga` methods | `"@Saga class {className} must declare at least one @EndSaga method, found 0"` |
| Lifecycle without @SagaStep | `@StartSaga`/`@EndSaga` without `@SagaStep` | `"Method {methodName} in {className} is annotated with @{lifecycle} but missing @SagaStep"` |
| Wrong param count | `@SagaStep` method with !=1 params | `"@SagaStep method {methodName} in {className} must accept exactly one parameter, found {count}"` |
| Non-@DomainEvent param | Param type missing `@DomainEvent` | `"@SagaStep method {methodName} parameter type {paramType} must be annotated with @DomainEvent"` |
| Invalid forStep reference | `forStep` references non-existent method | `"@SagaCompensation on {methodName}: forStep '{forStep}' does not reference an existing method in {className}"` |
| forStep not a @SagaStep | `forStep` references non-`@SagaStep` method | `"@SagaCompensation on {methodName}: forStep '{forStep}' must reference a @SagaStep method"` |
| Step returns a value (R8) | `@SagaStep` method with non-`void` return type | `"@SagaStep method {methodName} in {className} must return void; dispatch commands through the CommandGateway instead"` |
| Duplicate step event type (R9) | Two or more single-parameter `@SagaStep` methods on one event type | `"@Saga class {className} has more than one @SagaStep reacting to {eventType}: {methodName}, {methodName}"` |
| Handler on a saga (R10) | `@CommandHandler` method declared on a `@Saga` class | `"@Saga class {className} must not declare @CommandHandler method {methodName}"` |
| Multiple CommandGateway (R11) | >1 fields of declared type `CommandGateway` | `"@Saga class {className} must declare at most one CommandGateway field, found {count}"` |
| Handler command parameter count (R12) | `@CommandHandler` with !=1 `@Command`-typed params | `"@CommandHandler method {methodName} in {className} must declare exactly one @Command parameter, found {count}"` |
| Duplicate handler (R13, model error) | >1 `@CommandHandler` for one `@Command` type | `"Command {commandType} has more than one @CommandHandler: {className}.{methodName}, {className}.{methodName}"` |
| Aggregate or event identifier count (R14) | `@Aggregate`/`@DomainEvent` type without exactly one `@AggregateIdentifier` field | `"{className} must declare exactly one @AggregateIdentifier field, found {count}"` |
| Command identifier count (R14) | `@Command` type with >1 `@AggregateIdentifier` fields | `"@Command type {className} must declare at most one @AggregateIdentifier field, found {count}"` |
| Instance-handler command without identifier (R15, model error) | Command of a non-static `@Aggregate` handler method has no `@AggregateIdentifier` | `"@Command type {commandType} is handled by @Aggregate instance method {className}.{methodName} and must declare an @AggregateIdentifier field"` |
| Event aggregate not an aggregate (R16) | `@DomainEvent.aggregate()` names a non-`@Aggregate` class | `"@DomainEvent type {className} names aggregate {aggregateType}, which is not annotated @Aggregate"` |
| Loader shape (R17) | `@AggregateLoader` with !=1 params or non-`@Aggregate` return type | `"@AggregateLoader method {methodName} in {className} must take exactly one parameter and return an @Aggregate type"` |
| Saver shape (R17) | `@AggregateSaver` without exactly one `@Aggregate`-typed param | `"@AggregateSaver method {methodName} in {className} must take exactly one @Aggregate-typed parameter"` |
| Duplicate loader (R18, model error) | >1 well-formed `@AggregateLoader` for one aggregate type | `"Aggregate {aggregateType} has more than one @AggregateLoader: {className}.{methodName}, {className}.{methodName}"` |
| Duplicate saver (R18, model error) | >1 well-formed `@AggregateSaver` for one aggregate type | `"Aggregate {aggregateType} has more than one @AggregateSaver: {className}.{methodName}, {className}.{methodName}"` |
| Invalid retry policy (R19) | A `@SagaStep.retry` attribute violates R19 | `"@SagaStep method {methodName} in {className} has an invalid retry policy: {attribute} {reason}"` where `{reason}` is one of `must be at least 1, found {value}`, `must not be negative, found {value}`, `must be a finite number of at least 1.0, found {value}`, `must be 0 or at least initialBackoffMillis {initial}, found {value}`, `must not name Error type {typeName}`, `must keep its default when maxAttempts is 1` |
| StartCompensation without @SagaStep (R20) | `@StartCompensation` without `@SagaStep` | `"Method {methodName} in {className} is annotated with @StartCompensation but missing @SagaStep"` |
| StartCompensation with another lifecycle annotation (R20) | `@StartCompensation` with `@StartSaga` or `@EndSaga` | `"@StartCompensation method {methodName} in {className} cannot also be annotated with @{lifecycle}"` |
| Compensation returns a value (R21) | `@SagaCompensation` method with non-`void` return type | `"@SagaCompensation method {methodName} in {className} must return void"` |
| Compensation parameters (R21) | Parameters other than none or one `CompensationTrigger` | `"@SagaCompensation method {methodName} in {className} must declare no parameter or one CompensationTrigger parameter"` |
| Compensation is a step (R21) | `@SagaCompensation` method also `@SagaStep` | `"@SagaCompensation method {methodName} in {className} cannot also be annotated with @SagaStep"` |
| Duplicate compensation (R22) | >1 `@SagaCompensation` for one step | `"@SagaCompensation methods {methodName}, {methodName} in {className} both compensate step {stepName}"` |
| Outbox command without handler (R23, model error) | `@Command(delivery = OUTBOX)` type passed to `validateAll` with no `@CommandHandler` among the passed-in hosts | `"Command {commandType} is delivered through the outbox but has no @CommandHandler"` |
| Deadline without timeout step, timeout step without deadline, deadline started twice by one step, more than one timeout step (R24) | as named | `"@Saga class {Saga}: deadline '{name}' is started by step {step} but no @DeadlineExpired step handles it"`, `"... @DeadlineExpired step {step} names deadline '{name}', which no step starts"`, `"... deadline '{name}' is started more than once by step {step}"`, `"... deadline '{name}' has more than one @DeadlineExpired step: {steps}"` |
| Deadline duration (R25) | both or neither of `duration`/`durationFrom`; unparseable or negative fixed duration | `"@Saga class {Saga}: deadline '{name}' on step {step} must declare exactly one of duration and durationFrom"`, `"... has duration '{value}', which is not an ISO-8601 duration"` / `"..., which is negative"` |
| Deadline cancellation (R26) | unknown `cancelledBy` step, or the deadline's own timeout step | `"@Saga class {Saga}: deadline '{name}' is cancelled by '{step}', which is not a step of this saga"`, `"... is cancelled by its own @DeadlineExpired step {step}"` |
| Timeout step shape (R27, R28) | wrong parameter, an `associationProperty`, `@StartSaga`, or not a `@SagaStep`; an event step without `associationProperty` | `"@Saga class {Saga}: @DeadlineExpired step {step} must take no parameter or one DeadlineReached"`, `"... must not declare an associationProperty"`, `"... cannot also be @StartSaga"`, `"... method {m} declares @StartDeadline or @DeadlineExpired but is not a @SagaStep"`, `"@SagaStep method {m} in {Saga} must declare an associationProperty"` |
| Deadline on a step that leaves RUNNING (R29) | `@StartDeadline` on a `@StartCompensation` or `@EndSaga` step | `"@Saga class {Saga}: step {step} starts deadline '{name}' but also leaves RUNNING, so it would be cancelled at once"` |
| Compensation of a trigger step (R22) | `forStep` names a `@StartCompensation` step | `"@SagaCompensation method {methodName} in {className} compensates step {stepName}, which is a @StartCompensation step"` |

All class names and type names are simple names. For a `@CommandHandler` constructor, `{methodName}` is the declaring class's simple name. Lists in R9, R13, R18 and R22 messages are sorted in ascending lexicographic order (method names for R9 and R22, full `{className}.{methodName}` strings for R13 and R18), and R9, R13, and R18 emit one error per duplicated type, ordered by the type's simple name.

### Null Safety

- `AnnotationScanner.validate(null)` throws `IllegalArgumentException` immediately
- `AnnotationScanner.validateAll(null)`, or a collection containing a `null` element, throws `IllegalArgumentException` immediately
- `ValidationReport` rejects `null` lists and `null` elements with `IllegalArgumentException` and copies both lists
- `SagaValidationResult` constructor uses `List.copyOf()` to reject null elements and ensure immutability

### SPI Error Contracts (for future implementors)

- `StorageProvider.save(null)` — implementations should throw `IllegalArgumentException`
- `StorageProvider.findById(null)` — implementations should throw `IllegalArgumentException`
- `EventDispatcher.dispatch(null)` — implementations should throw `IllegalArgumentException`
- `EventDispatcher` distributed implementations should handle serialization failures gracefully (e.g., wrap in a transport-specific exception) rather than propagating raw serialization errors to callers

These contracts are documented in Javadoc on the SPI interfaces. Enforcement is the responsibility of each implementation module (future specs).

## Testing Strategy

### Testing Framework

- **Unit testing**: JUnit 5 (Jupiter)
- **Property-based testing**: jqwik (Java property-based testing library, integrates with JUnit 5)
- **Assertions**: AssertJ for fluent assertions

### Dual Testing Approach

Both unit tests and property-based tests are required. They serve complementary purposes:

- **Unit tests** verify specific examples, edge cases, and error messages
- **Property tests** verify universal rules across randomly generated inputs

### Unit Tests

Unit tests focus on concrete examples and edge cases:

1. **Annotation metadata tests** — verify `@Target`, `@Retention`, and attributes for all 8 annotations via reflection (covers Requirements 1.1, 1.2, 2.1, 2.2, 3.1, 3.2, 4.1, 4.2, 4.3, 5.1, 5.2, 5.3, 7.1–7.3, 8.1–8.3)
2. **Example saga integration test** — validate `OrderProcessingSaga` passes the scanner (covers Requirements 12.1–12.9)
3. **Specific error message tests** — verify exact error messages for each validation failure category
4. **Null input tests** — verify `IllegalArgumentException` for null inputs

### Property-Based Tests

Each correctness property maps to a single property-based test. Tests use jqwik to generate randomized saga class structures.

**Generator strategy**: Since we can't generate arbitrary Java classes at runtime, we use a **model-based approach**. We define a `SagaClassModel` that describes the structure of a saga class (number of @SagaId fields, their types, number of @StartSaga methods, etc.). jqwik generates random `SagaClassModel` instances. A test helper uses `ByteBuddy` or pre-built test fixture classes to create actual Java classes matching the model, then runs the scanner against them.

Alternative simpler approach: maintain a set of pre-built test fixture classes (valid and invalid saga classes covering all rule combinations) and use jqwik's `@ForAll` with `@From` to select from them. This is more practical for annotation validation testing.

**Property test configuration:**
- Minimum 100 iterations per property test
- Each test tagged with: `Feature: saga-forge-framework, Property {number}: {property_text}`

**Property test list:**

| Test | Property | Description |
|------|----------|-------------|
| `sagaIdCardinalityEnforcement` | Property 1 | For any saga class with wrong @SagaId count/type, validation fails |
| `lifecycleMethodCardinalityEnforcement` | Property 2 | For any saga class with wrong @StartSaga/@EndSaga counts, validation fails |
| `lifecycleRequiresSagaStepCoOccurrence` | Property 3 | For any lifecycle method without @SagaStep, validation fails |
| `sagaStepParameterValidation` | Property 4 | For any @SagaStep with wrong param count or non-@DomainEvent param, validation fails |
| `compensationForStepReferenceValidity` | Property 5 | For any @SagaCompensation with invalid forStep, validation fails |
| `validSagaClassesPassValidation` | Property 6 | For any structurally valid saga class, validation passes |
| `nonConcreteSagaClassesRejected` | Property 7 | For any interface/abstract @Saga class, validation fails |
| `validationResultImmutability` | Property 8 | For any SagaValidationResult, errors list is unmodifiable |
| `retryPolicyValidity` | Property 29 | For any generated retry policy, R19 errors appear exactly for the violated rules |

Properties 9 to 20 are covered by fixture-based tests with exact error messages: Properties 9 to 13 in `ReflectiveAnnotationScannerTest` (Properties 10 to 13 in its nested `TransactionalStepSequenceRuleTests`), and Properties 14 to 20 in `ValidateAllTest`.

### Test Location

All tests reside in `saga-forge-core/src/test/java/io/github/gkosharovdev/sagaforge/core/`:
- `scanner/ReflectiveAnnotationScannerTest.java` — unit tests
- `scanner/ReflectiveAnnotationScannerPropertyTest.java` — property-based tests
- `scanner/fixtures/` — pre-built test fixture saga classes
- `annotation/AnnotationMetadataTest.java` — annotation reflection tests
- `example/OrderProcessingSagaValidationTest.java` — example integration test
