# Implementation Plan: Spring Context Tests Without a Database

**Branch**: `020-spring-context-tests` | **Date**: 2026-11-27 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `specs/020-spring-context-tests/spec.md`

## Summary

A Spring Boot application's context test switches on Saga Forge's test mode, with `@AutoConfigureSagaForgeTest` or
`SagaForgeTestMode.initializer()`. The context then starts with the real starter, the real runtime and the
application's own beans. Saga Forge's storage, context store, delivery and clock become the fixture's in-memory parts,
and delivery is synchronous on the committing thread.

The work spans three modules:
- **New module `saga-forge-spring-boot-test`.** It holds one auto-configuration that is ordered before the starter's,
  and an import filter that removes the starter's Postgres, Modulith-interop, in-memory-transport and JDBC-transaction
  configurations. Transaction-aware decorators hold delivery until the application's transaction commits. A
  `TestTransactionBoundary` snapshots the in-memory state per Spring transaction. When the application has none, an
  in-memory `PlatformTransactionManager` is supplied.
- **`saga-forge-test`.** It gains one public assembly, `InMemorySagaInfrastructure`, which `SagaFixture` itself is
  rebuilt on. It also gains `SagaFixture.whenInvoking(Runnable)` and `reset()`. The test view is a `SagaFixture`
  attached to the context.
- **Starter.** It gains one additive extension point, `SagaRuntimeCustomizer`.

Acceptance is a no-database context test in each Spring example (research R1 to R15).

## Technical Context

**Language/Version**: Java 21 (`maven.compiler.release` 21), CI also on JDK 25.

**Primary Dependencies**:
- New module: `saga-forge-spring-boot-starter`, `saga-forge-test`, Spring Boot 4.1 `spring-boot-autoconfigure`,
  Spring Framework 7 `spring-tx` and `spring-test`.
- Spring example, test scope: `spring-data-keyvalue`, version from the Spring Data BOM.

**Storage**: none new. The in-memory storage is test-scope only (DEC-020-01). Postgres is untouched.

**Testing**:
- JUnit 5 and AssertJ, as in the repository.
- Spring's `TestContextManager` driven by hand covers the annotation path (G-008-04 forbids `SpringExtension` here).
- `SpringApplicationBuilder` and `ApplicationContextRunner` for the rest.
- Testcontainers only for SC-006's Postgres case.

**Target Platform**: JVM library, test scope in applications.

**Project Type**: library (multi-module Maven).

**Performance Goals**: SC-002 (three example scenarios in under 2 s after context start, context start under 10 s) and
SC-004 (a one-hour deadline tested in under 1 s of real time).

**Constraints**:
- `saga-forge-test` keeps core and runtime as its only dependencies.
- No property can enable the test mode.
- No third copy of the in-memory doubles (SC-007).
- Spotless formatting.
- The release build with Javadoc stays green.

**Scale/Scope**:
- New module: about 12 classes.
- Fixture: 1 public type plus refactoring.
- Starter: 1 interface plus 1 constructor-parameter change.
- 2 example context tests.
- Docs: a guide page, the README, the agents skill and `llms-full.txt`.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-checked after Phase 1 design (below).*

| Principle | Assessment |
|---|---|
| I. Zero-Dependency Core | **Pass.** Core and runtime are untouched. Spring code lives only in the starter and the new module. `saga-forge-test` stays Spring-free (R4). |
| II. Annotation-Driven, Declarative Style | **Pass.** The saga model is unchanged. The switch is a Spring Boot test annotation, which is the convention for test slices, and the hooks are framework-owned SPIs (`SagaRuntimeCustomizer`). |
| III. Formal Spec Conformance | **Pass.** No annotation semantics, scanner rule or `SagaContext`/`SagaLifecycle` contract changes, so no new correctness property is needed. Properties 1 to 50 still hold, because the same runtime runs. The feature follows the Speckit flow. |
| IV. Explicit, Narrow Scope | **Pass, by the owner's decision.** In-memory storage is not a fourth storage kind: it is test-scope only, never selectable in production (DEC-020-01, 2026-11-27, spec D1). SC-006 proves it. No transport is added: the loop-back is the fixture's existing test double. |
| V. Documentation Hierarchy | **Pass.** `docs/architecture.md` gains a short "Testing a Spring application" paragraph in the module responsibilities section. The guide page cites compiling sources. |
| Workflow: composition over inheritance | **One justified subclass.** `InMemoryTransactionManager extends AbstractPlatformTransactionManager`, which is Spring's documented extension point for transaction managers (R5). Everything else is composition: decorators, the assembly and delegation. |
| Workflow: abstractions tested first | **Pass.** `InMemorySagaInfrastructure` has two callers: `SagaFixture.build()` and the Spring test mode. The existing fixture suite and the new module's tests exercise it. `SagaRuntimeCustomizer` has the test mode as its caller and a dedicated starter test. |
| Workflow: recognisable abstractions | Rated below. |
| Workflow: design skills | `effective-java`, `clean-code-java` and `solid-design-review` are proposed for loading before `/speckit-implement`. Their main points are already applied here: static factories, immutable value types, small focused types, no boolean flag arguments in the public API. |

**Abstraction ratings** (community familiarity: high, medium or low):

| Abstraction | Rating | Why |
|---|---|---|
| `@AutoConfigureSagaForgeTest` | high | Spring Boot's `@AutoConfigure…` test annotations (`@AutoConfigureMockMvc`, `@AutoConfigureTestDatabase`). |
| `SagaRuntimeCustomizer` | high | Spring Boot's `…Customizer` beans, and the starter's own `EventReceiverCustomizer`. |
| `ContextCustomizerFactory`, `TestExecutionListener`, `AutoConfigurationImportFilter` | high (Spring SPIs) | Used as Spring uses them, never renamed. |
| `InMemoryTransactionManager` | high | Spring Batch's `ResourcelessTransactionManager` is the well-known precedent. |
| `TransactionAwareEventDispatcher`/`Outbox` | high | Spring's `TransactionAwareCacheDecorator` and `TransactionAwareDataSourceProxy`. |
| `InMemorySagaInfrastructure` (+ `Snapshot`) | medium-high | DDD's infrastructure layer, plus the memento pattern. Rejected names are in R4. |
| `SynchronousDelivery` | medium | Plain description of the behaviour (MassTransit's in-memory harness delivers the same way). It is package-private. |
| `SagaFixture.whenInvoking` | high | Follows the fixture's own `when…` family and Axon's `when…` style. |

**Gate result**: pass, no violations to track.

## Project Structure

### Documentation (this feature)

```text
specs/020-spring-context-tests/
├── spec.md
├── plan.md              # this file
├── research.md          # R1–R15
├── data-model.md
├── quickstart.md
├── contracts/
│   ├── spring-test-mode.md
│   ├── fixture-and-infrastructure.md
│   └── starter-customizer.md
├── checklists/requirements.md
└── tasks.md             # /speckit-tasks
```

### Source Code (repository root)

```text
pom.xml                                            # + <module>saga-forge-spring-boot-test</module>, release profile list
saga-forge-test/src/main/java/io/github/gkosharovdev/sagaforge/test/
├── InMemorySagaInfrastructure.java                # new public assembly (R4)
├── SagaFixture.java                               # build() over the infrastructure; whenInvoking, reset, attached mode
├── LoopBackTransport.java                         # receivers instead of runtime, configurable bound, recording sink
├── FixtureTransactions.java                       # drives Snapshots
└── FixtureCommandInterceptor.java                 # rollback through the infrastructure
saga-forge-spring-boot-starter/src/main/java/io/github/gkosharovdev/sagaforge/spring/runtime/
├── SagaRuntimeCustomizer.java                     # new (R11)
└── SagaRuntimeConfiguration.java                  # applies customizers
saga-forge-spring-boot-test/                       # new module
├── pom.xml
├── README.md
└── src/
    ├── main/java/io/github/gkosharovdev/sagaforge/spring/test/
    │   ├── AutoConfigureSagaForgeTest.java
    │   ├── SagaForgeTestMode.java
    │   ├── SagaForgeTestAutoConfiguration.java
    │   ├── SagaForgeTestAutoConfigurationFilter.java
    │   ├── SagaForgeTestContextCustomizerFactory.java
    │   ├── SagaStateResetTestExecutionListener.java
    │   ├── InMemoryTransactionManager.java
    │   ├── TestTransactionBoundary.java
    │   ├── TransactionAwareEventDispatcher.java
    │   ├── TransactionAwareOutbox.java
    │   ├── SynchronousDelivery.java
    │   └── TestModeBeanCheck.java
    ├── main/resources/META-INF/
    │   ├── spring.factories                       # ContextCustomizerFactory, TestExecutionListener, AutoConfigurationImportFilter
    │   └── spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports
    └── test/java/io/github/gkosharovdev/sagaforge/spring/test/
        ├── app/                                    # small test applications: order saga, deadline saga, retrying step
        ├── TestModeWiringTest.java                 # beans present/absent (FR-005, FR-006)
        ├── TestModeDeliveryTest.java               # staging, rollback, bound, nested commits (FR-008, FR-012, FR-013)
        ├── TestModeTransactionsTest.java           # own manager vs application manager, REQUIRES_NEW in delivery, lock
        ├── TestModeMisconfigurationTest.java       # FR-007, FR-011
        ├── TestModeTimeTest.java                   # FR-014, FR-015
        ├── TestModeAnnotationTest.java             # TestContextManager by hand (R14)
        ├── TestModeIsolationTest.java              # FR-020
        ├── TestModeModulithTest.java               # interop on, Modulith on class path: own log, listeners still called
        └── ProductionUnaffectedTest.java           # SC-006 (+ container case)
saga-forge-example-spring/src/test/java/.../OrderApplicationContextTest.java     # FR-021
saga-forge-example-jmolecules/src/test/java/.../OrderApplicationContextTest.java # FR-022
docs/guide/spring-context-tests.md, docs/guide/limitations.md, mkdocs.yml nav, docs/agents/saga-forge/SKILL.md,
docs/agents/AGENTS-snippet.md, llms-full.txt, saga-forge-spring-boot-starter/README.md, saga-forge-test/README.md,
docs/architecture.md, AGENTS.md (module map + status), .specify/memory/memory.md (G-020-*), roadmap.md (020 done)
```

**Structure Decision**: one new Maven module, `saga-forge-spring-boot-test`, beside the starter (spec D2). All other
changes are additive edits to `saga-forge-test`, the starter and the two Spring examples.

## Phase 0 — Research

Complete: [research.md](research.md), R1 to R15. No `NEEDS CLARIFICATION` remains. The three scope questions were
settled by the user before specification (spec D1 to D3).

## Phase 1 — Design

Complete:
- [data-model.md](data-model.md): types, visibility, the delivery state machine and FR traceability.
- [contracts/](contracts/): the test mode, the infrastructure and fixture additions, and the starter customizer.
- [quickstart.md](quickstart.md): eight validation scenarios.

**Spec amendments made at plan time** (spec updated in the same change):
1. The `sagaforge` endpoint reports the relay and the message log, so it is absent in test mode (R11). FR-016 now
   names the startup log line, and US2 scenario 3 uses the `sagas` endpoint.
2. `saga-forge.storage.type` naming an absent module still fails as in production. The test mode does not rewrite
   properties (R2). The spec edge case changes accordingly.
3. Concurrent callers are serialised by the test mode's lock (R7, G-020-05). The spec edge case says so.

### Post-design Constitution Check

The design introduced no new violation:
- Principle I holds: `saga-forge-test`'s POM gains no dependency.
- Principle IV holds: the only path to in-memory storage is the marker, which no property sets.
- The single subclass is justified above.
- Every new public type has a caller and a test listed in the structure above.

## Implementation order (for `/speckit-tasks`)

1. **Infrastructure refactor in `saga-forge-test`.** Add `InMemorySagaInfrastructure` and rebuild `SagaFixture` on it.
   The whole fixture suite must stay green before anything else. Then add `whenInvoking` and `reset`.
2. **`SagaRuntimeCustomizer` in the starter,** with its test.
3. **The new module:** marker and initializer, filter, auto-configuration with beans, transactions, decorators and
   delivery, the conflict check, then the annotation path and the reset listener.
4. **Module tests:** the scenarios of quickstart 3, 5, 6 and 7, plus the wiring, delivery, transactions and Modulith
   cases.
5. **Example context tests:** Spring, then jMolecules.
6. **Docs, release profile, memory.md, roadmap and AGENTS.md;** then the full build with container suites and the
   release build.

## Gaps recorded

These are recorded in `.specify/memory/memory.md`, "Spring context tests (020)", as G-020-01 to G-020-07:
- G-020-01: synchronous delivery hides relay timing and ordering.
- G-020-02: application test doubles are not rolled back.
- G-020-03: G-009-02 remains.
- G-020-04: no application storage or outbox beans in test mode.
- G-020-05: Saga Forge transactions are serialised in test mode.
- G-020-06: the `@SpringBootTest` path is not run in this repository.
- G-020-07: an application's non-primary `Clock` does not follow the test clock.

## Complexity Tracking

No constitution violations. Nothing to justify beyond the one subclass above.
