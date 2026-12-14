# Spring context tests without a database

[`SagaFixture`](testing.md) tests one saga's logic without Spring. To test the whole application, meaning your services,
your Spring configuration and listeners, and the sagas they start, `saga-forge-spring-boot-test` runs the Spring context
with Saga Forge in **test mode**. The starter builds the runtime from your beans as in production. Saga Forge's storage
and transport are in memory, delivery is synchronous and time is a test clock. When a call into your application
returns, every saga it started or moved on has done its work, so the test asserts right after it. There is no
polling, no database and no container.

```xml
<dependency>
    <groupId>io.github.gkosharovdev</groupId>
    <artifactId>saga-forge-spring-boot-test</artifactId>
    <version>0.10.0</version> <!-- first shipped in the release after 0.5.0 -->
    <scope>test</scope>
</dependency>
```

The test mode replaces only Saga Forge's own parts. **Your repositories stay yours**: back them with something in
memory in the test (a Spring Data map repository, an in-memory class), and exclude the database auto-configuration.

## With `@SpringBootTest`

Annotate the test class with `@AutoConfigureSagaForgeTest` and inject the `SagaFixture`:

```java
  @SpringBootTest(
      classes = OrderTestApp.class,
      webEnvironment = SpringBootTest.WebEnvironment.NONE,
      properties = NO_DATABASE)
  @AutoConfigureSagaForgeTest
  static class AnnotatedSample {

    @Autowired OrderService orders;
    @Autowired SagaFixture sagas;

    void placesAnOrder() {
      sagas
          .whenInvoking(() -> orders.place("a-1"))
          .instance(OrderSaga.class, "a-1")
          .expectStatus(SagaStatus.COMPLETED);
      sagas.clock().advance(Duration.ofHours(1));
    }

    void startsEmpty() {
      assertThatThrownBy(() -> sagas.instance(OrderSaga.class, "a-1"))
          .isInstanceOf(SagaExpectationError.class);
      assertThat(sagas.clock().instant()).isEqualTo(FixtureClock.DEFAULT_START);
      orders.place("a-2");
      assertThat(sagas.instance(OrderSaga.class, "a-2").sagaId()).isEqualTo("saga-1");
    }
  }
```

Source: `saga-forge-spring-boot-test/src/test/java/io/github/gkosharovdev/sagaforge/spring/test/TestModeAnnotationTest.java`.

Each test method starts from empty Saga Forge state, with the clock at `FixtureClock.DEFAULT_START` and ids at
`saga-1`. The Spring context itself is cached and shared as usual.

## With `SpringApplicationBuilder`

Without the Spring test framework, pass the initializer and take the fixture from the context. This is the Spring
example's test: a Spring Data map repository replaces the JDBC one, and the three scenarios of its Postgres container
test finish in well under two seconds:

```java
  @BeforeAll
  static void start() {
    context =
        new SpringApplicationBuilder(
                OrderApplication.class,
                MapRepositoriesConfiguration.class,
                FailingPlacementConfiguration.class)
            .initializers(SagaForgeTestMode.initializer())
            .web(WebApplicationType.NONE)
            .properties("spring.autoconfigure.exclude=" + NO_DATABASE)
            .run();
    sagas = SagaForgeTestMode.fixture(context);
    startedAt = System.nanoTime();
  }
```

```java
    placement.place("order-2", new BigDecimal("9.99"), false);
    assertThat(sagas.instance(OrderProcessingSaga.class, "order-2").status())
        .isEqualTo(SagaStatus.COMPENSATED);
    assertThat(orders.findById("order-2").orElseThrow().status())
        .isEqualTo(Order.Status.OUT_OF_STOCK);
    assertThat(payments.refunds()).containsValue(new BigDecimal("9.99"));
```

Source: `saga-forge-example-spring/src/test/java/io/github/gkosharovdev/sagaforge/example/spring/OrderApplicationContextTest.java`.

With this switch, call `sagas.reset()` yourself between tests when they need to start empty. A reset starts saga ids
and command ids again from 1, so a stand-in that keys its records by them (an idempotency key built from `CommandId`,
say) sees the same keys again. Either let tests that share a context run without a reset, or reset your stand-ins
too.

Spring Data JDBC and the map module both on the class path put Spring Data in strict repository mode, and then
`@EnableMapRepositories` does not claim a `@Table` entity. Declare the repository through its
`KeyValueRepositoryFactoryBean`, as the example's `MapRepositoriesConfiguration` does. A plain repository class can be
replaced by an in-memory subclass under the same bean name
(`saga-forge-example-jmolecules/src/test/java/io/github/gkosharovdev/sagaforge/example/jmolecules/InMemoryOrderRepository.java`).
Keep such test configuration out of the application's component scan: don't annotate it `@Configuration` when it lives
in a scanned package. Pass it as a source instead.

## What the test sees

- **Transactions.** An event published, or a command sent, inside a Spring transaction is delivered after it commits.
  A rollback drops it and restores Saga Forge's state, so a rolled-back call starts no saga. Your own test doubles are
  not rolled back. The test mode uses the application's `PlatformTransactionManager` and adds an in-memory one only when
  there is none.
- **Rollback-only.** A command handler that runs inside the caller's transaction (immediate delivery) and fails marks
  that transaction rollback-only, even when the caller catches the exception. The commit then throws
  `UnexpectedRollbackException`, in the test mode just as on Postgres.
- **Retries and set-aside commands.** A failing outbox command is redelivered at once, up to
  `saga-forge.transport.max-attempts`. Retry waits move the test clock instead of sleeping. An outbox command sent
  outside a saga that is given up for good shows as set aside:

```java
    sagas
        .whenInvoking(() -> orders.sendReceipt("e-7", () -> {}))
        .expectCommandSetAside(SendReceipt.class, FailureClassification.FINAL);
```

Source: `saga-forge-spring-boot-test/src/test/java/io/github/gkosharovdev/sagaforge/spring/test/TestModeExpectationsTest.java`.

- **Operator actions on set-aside commands.** `sagas.messages()` (also the context's `MessageOperations` bean, so the
  `sagamessages` endpoint works) lists, redelivers and discards them:

```java
    sagas
        .whenMessageOperator(
            messages -> assertThat(messages.discard(id, OPERATOR).applied()).isTrue())
        .expectCommandDiscarded(NotifyPartner.class);
```

Source: `saga-forge-spring-boot-test/src/test/java/io/github/gkosharovdev/sagaforge/spring/test/MessageOperationsTestModeTest.java`.

- **Time.** `sagas.whenTimeElapses(Duration.ofHours(1))` moves the clock and runs the deadlines and scheduled commands
  that came due. Application code that injects the primary `Clock` sees the test time.
- **Lookups.** `sagas.instance(type, associationValue)` fails when several instances match. Use
  `sagas.operations().findByAssociation(...)` to see them all. `aggregate(...)` and `givenAggregates(...)` are not
  available: your repositories hold your aggregates.

## Asynchronous listeners

Synchronous delivery runs on the calling thread. An `@Async` listener, Spring Modulith's `@ApplicationModuleListener`
among them, runs on the application's task executor, so the call returns before that listener and the saga work it
causes. Run such listeners on the calling thread in the test:

```java
  /** Runs {@code @Async} listeners on the calling thread. */
  @Configuration(proxyBeanMethods = false)
  static class SynchronousExecutor {

    @Bean
    SyncTaskExecutor applicationTaskExecutor() {
      return new SyncTaskExecutor();
    }
  }
```

Source: `saga-forge-spring-boot-test/src/test/java/io/github/gkosharovdev/sagaforge/spring/test/TestModeModulithTest.java`.

Or keep the executor and await the listener (with Spring Modulith's `Scenario`, for example).

## Conflicts and startup failures

Model and configuration errors fail the context exactly as in production. An application bean of type
`StorageProvider`, `SagaContextStore`, `EventDispatcher`, `Outbox` or `MessageStore` fails test-mode startup, because
the test mode supplies those. Remove the bean from the test context, for example with a profile.
`EventReceiverCustomizer` and `SagaRuntimeCustomizer` beans are applied as usual.

## What it does not show

Synchronous delivery hides the relay's poll latency, leasing, per-aggregate ordering under concurrent callers and
redelivery after a crash. Saga Forge transactions also run one at a time in the test mode, so concurrency differs from
Postgres. Keep a container test for those. See [Limitations](limitations.md).

The module's [README](../../saga-forge-spring-boot-test/README.md) lists everything the test mode replaces.
