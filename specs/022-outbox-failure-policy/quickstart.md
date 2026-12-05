# Quickstart: Validating the Failure Policy for Outbox Commands

**Feature**: `specs/022-outbox-failure-policy` | Contracts: [contracts/](contracts/)

## Prerequisites

- JDK 21 (CI also JDK 25), Maven, Docker for the container suites.
- Build once: `mvn -q -DskipTests install`.

## Scenarios

| # | Proves | Where | Run | Expected |
|---|---|---|---|---|
| 1 | Classification order and parity (C1 to C3, Property 52) | core | `mvn -pl saga-forge-core test -Dtest='FailureClassifiers*,ExceptionTypeClassifier*,FailureCauses*'` | green; parity property over 1,000 generated chains |
| 2 | R34 | core scanner | `mvn -pl saga-forge-core test -Dtest='*CommandRetry*'` | each violation rejected with "R34" |
| 3 | A configured domain rejection compensates after 1 attempt (US1, SC-001) | jMolecules example | `mvn -pl saga-forge-example-jmolecules test` | fixture test: one handler attempt, `COMPENSATED`, trigger `decidingType` = the domain exception |
| 4 | Budgets 8 and 2 (US2, SC-002) | transport | `mvn -pl saga-forge-transport-inmemory test -Dtest='*CommandRetryBudget*'` | attempt counts and due times as in [command-retry-budget.md](contracts/command-retry-budget.md) |
| 5 | `CommandFailed` exactly once (US3, Property 53, SC-004) | runtime + transport | `mvn -pl saga-forge-runtime,saga-forge-transport-inmemory test -Dtest='*CommandFailed*'` | one event for a non-saga command, none for a saga-scoped one, one after an injected report failure |
| 6 | Fixture and Spring test mode (US5) | test, spring-boot-test, Spring example | `mvn -pl saga-forge-test,saga-forge-spring-boot-test,saga-forge-example-spring test` | `expectCommandFailed` passes; classifier beans classify in test mode |
| 7 | Resilience4j advice and adapter, JDK proxy refusal, outbox wrapping (US4, US6) | starter | `mvn -pl saga-forge-spring-boot-starter test -Dtest='Resilience4j*,HandlerProxy*,ApplicationEventPublishingOutbox*'` | advice once per handling; open breaker → backoff; JDK proxy → startup failure; outbox + dispatcher bean starts |
| 8 | Postgres V7, cause chain round trip, interop `CommandFailed`, lazy connection probe | storage, starter | `mvn -Pcontainer-tests -pl saga-forge-storage-postgres,saga-forge-spring-boot-starter verify` | `SchemaSnapshotTest` V7 matches; old rows read `unknown(causeType)`; probe result recorded |
| 9 | No regression (SC-007) | all | `mvn -Pcontainer-tests verify` | whole build green; skips as in 021 |
| 10 | Release build | all | `mvn -P release -Dgpg.skip -DskipTests install` | Javadoc clean |

## Manual check (Spring example)

1. In `saga-forge-example-spring`, set `saga-forge.failures.final-types=<the example's stock rejection>` and remove the
   rejection's `FinalFailure` marker.
2. Run the context test for the rejection path: the saga compensates after one attempt.
3. Open `/actuator/sagaforge`: `failures.classifiers` lists the type-list classifier first.

## Documentation checks

- `docs/guide/` recipe "Resilience4j inside a command handler" and the classification/budget page compile from the
  examples' sources; `docs/guide/build-llms-full.sh` leaves `llms-full.txt` unchanged after regeneration.
- `ReadmePropertiesTest` passes with the new properties.

## Baseline (T001, 2026-12-05, master `01fe3e3`)

`mvn -pl saga-forge-core,saga-forge-runtime,saga-forge-transport-inmemory,saga-forge-test test`: core 647, runtime 935
(1 skipped: `TelemetryOverheadTest`), transport 152, fixture 124; 0 failures.

## Results (T070, 2026-12-05, branch `022-outbox-failure-policy`)

- Scenarios 1 to 9: covered by `mvn -Pcontainer-tests verify`, green: 2,698 tests, 0 failures, 8 skipped
  (the same count as 021; among them `TelemetryOverheadTest` and the five Modulith scheduling cases). Two earlier runs failed and were fixed: the starter's schema tests still treated
  V6 as the latest version (18 failures, expectations moved to V7), and a dual-role object declared as `Outbox` became a
  second `EventDispatcher` (2 failures in `TestModeMisconfigurationTest`; the wrapper now keeps the roles the bean is
  declared with).
- Scenario 8's probe: pooled `DataSource` 1 active connection, 0 idle in transaction during the remote call; lazy
  proxy 0 and 0 (research R11, recipe 7).
- Scenario 10: `mvn -P release -Dgpg.skip -DskipTests install` green after fixing one Javadoc link in `CommandFailed`.
- Manual check: run as automated tests instead. `CommandFailedPolicyContextTest` (Spring example) shows a type listed in
  `saga-forge.failures.final-types` given up on after one attempt, and `SagaForgeEndpointFailuresTest` shows the
  endpoint's `failures.classifiers`. The example's stock rejection keeps its `FinalFailure` marker, since the
  canonical example teaches markers; the jMolecules example shows the property path for a saga's own command.
- Documentation: `build-llms-full.sh` regenerates `llms-full.txt` (now including the new page);
  `ReadmePropertiesTest` passes.

