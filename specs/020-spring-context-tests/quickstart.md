# Quickstart: validating Spring context tests without a database

**Feature**: `specs/020-spring-context-tests`

These scenarios prove the feature end to end. Contracts: [spring-test-mode.md](contracts/spring-test-mode.md),
[fixture-and-infrastructure.md](contracts/fixture-and-infrastructure.md),
[starter-customizer.md](contracts/starter-customizer.md).

## Prerequisites

- JDK 21. No Docker is needed for scenarios 1 to 6.
- `mvn -pl saga-forge-spring-boot-test -am install -DskipTests` once, so the examples resolve the new module.

## Scenario 1 — The Spring example, no database (US1, SC-001, SC-002)

```bash
mvn -pl saga-forge-example-spring verify -Dtest=OrderApplicationContextTest
```

Expected:
- The context starts with no data source. The JDBC auto-configurations are excluded, `OrderRepository` is a Spring
  Data map repository, and the web application type is `NONE`. The log shows
  `saga.testMode storage=in-memory delivery=synchronous transactions=in-memory`.
- `place("order-1", 42.00, true)` returns with the saga `COMPLETED` and the charge recorded.
- `place("order-2", 9.99, false)` returns with the saga `COMPENSATED` and the refund recorded.
- `place("order-3", -1.00, true)` returns with the saga `FAILED` and `FailedOrders` holding `order-3` exactly once.
- The test has no sleep and no await. Its three scenarios run in under 2 seconds after context start.

## Scenario 2 — Rollback drops the start (US1 scenario 4, FR-008)

The same test class calls a test-only `@Transactional` method. The method places an order and then throws.

Expected: no instance exists for that order id, and the test view's lookup fails, naming `OrderProcessingSaga` and the
id.

## Scenario 3 — Wiring mistakes (US2, SC-003)

```bash
mvn -pl saga-forge-spring-boot-test verify -Dtest=TestModeMisconfigurationTest
```

Expected: each case of the starter's `MisconfigurationTest` that is not about storage fails the same way in test mode,
with the same failure-analyzer description and action. The cases are an invalid saga, a handler host without a bean,
several runtimes and a bad property. The test also starts a context with an application `StorageProvider` bean, which
fails with the FR-011 message.

## Scenario 4 — Expectations through the fixture (US3)

In the Spring example's context test:
`sagas.whenInvoking(() -> placement.place("order-2", ...)).instance(OrderProcessingSaga.class, "order-2")` is followed
by `expectStatus(COMPENSATED)`, `expectCompensations("compensatePayment")` (the compensation method's name; amended 2026-11-30) and `expectOutcomeEvent(SagaCompensated.class)`.

Expected: these expectations pass. A wrong one throws `SagaExpectationError` in the fixture's message style.

## Scenario 5 — Time (US4, SC-004)

```bash
mvn -pl saga-forge-spring-boot-test verify -Dtest=TestModeTimeTest
```

The test uses a test application with a deadline saga and a retrying step.

Expected:
- `whenTimeElapses(PT1H)` runs the timeout step.
- At `PT59M` the deadline is still open.
- A step that fails transiently twice completes on attempt 3.
- No case takes more than 1 second of real time.

## Scenario 6 — Isolation and the annotation path (US5, SC-005, R14)

```bash
mvn -pl saga-forge-spring-boot-test verify -Dtest='TestModeAnnotationTest,TestModeIsolationTest'
```

Expected:
- A `TestContextManager` driven by hand over a class annotated `@AutoConfigureSagaForgeTest` creates the marker, the
  `SagaFixture` bean and the in-memory beans.
- `beforeTestMethod` resets the state: two methods that start the same association each see `expectStarted()`.
- Run twice, with `-Dsurefire.runOrder=reversealphabetical`, the results are the same.

## Scenario 7 — Production never picks in-memory storage (SC-006)

```bash
mvn -pl saga-forge-spring-boot-test verify -Dtest=ProductionUnaffectedTest
```

Expected: with the module on the class path but no switch, a context assembles Postgres storage exactly as without the
module (Testcontainers case under `-Pcontainer-tests`). Without a `DataSource`, it fails with the starter's "no
storage" analyzer message and never falls back to in-memory storage.

## Scenario 8 — Whole build (SC-008)

```bash
mvn -Pcontainer-tests verify
```

```bash
mvn -P release -Dgpg.skip -DskipTests install
```

Expected: both pass. `docs/guide/build-llms-full.sh` leaves `llms-full.txt` unchanged after the docs tasks.
