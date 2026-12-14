# Saga Forge Gap Register

A running register of known gaps, deferred decisions and limitations noticed during work, each to be
addressed later. Agents add an entry whenever they notice one, instead of silently fixing or ignoring it
(AGENTS.md "Agent Working Rules For This Repo"). Durable project rules stay in `AGENTS.md`; entries here
point to them rather than repeating them.

Entry format: `### <ID>: <title>` with **Description**, **Origin** (file/section) and **Status**
(`open`, or `closed` with the closing change). IDs are `G-<feature or area>-NN` and are never reused.

## 003-postgres-saga-persistence

### G-003-01: First-save lifecycle history is incomplete
- **Description**: On an instance's first `save()`, steps already `COMPLETED` get no `STEP_COMPLETED`
  history entry, and `CREATED` is emitted even when the first `status` is `RUNNING`.
- **Origin**: `specs/003-postgres-saga-persistence/data-model.md` "Derivation algorithm" step 2;
  `contracts/saga-lifecycle-entry.md`.
- **Status**: moot (004, T020 to T022, T033, T038, T039): no derivation exists any more. The engine's creation
  write hands `[CREATED]` over with every step `NOT_RUN`, and `LifecycleHistoryDerivation` is deleted.

### G-003-02: Stale writers differing only in `state`/`associations` are not detected
- **Description**: The forward-transition check only looks at completed steps and terminal status, so two
  stale writers whose snapshots differ only in `state` or `associations` both pass and the last write wins.
  FR-010's "diverging attempts" reads broader than this.
- **Origin**: `specs/003-postgres-saga-persistence/contracts/concurrency-control.md` "Forward transition";
  spec.md FR-010.
- **Status**: open (explicitly deferred by the user, 2026-11-05).

### G-003-03: First-save race rejects identical concurrent first saves
- **Description**: With no row to lock on the first save, the `RETURNING (xmax = 0)` check rejects the second
  of two concurrent first saves even when both snapshots are identical, unlike the idempotent re-save that
  quickstart.md scenario 12 accepts for an existing instance.
- **Origin**: `specs/003-postgres-saga-persistence/tasks.md` T021, T025; quickstart.md scenario 12.
- **Status**: open. Implemented as specified by T025 (`PostgresStorageProvider.save`); `ConcurrencyControlTest`
  covers only diverging concurrent first saves, not the identical case.

### G-003-04: Same-save multi-step ordering is a tiebreak
- **Description**: Steps newly completed in one `save()` get `STEP_COMPLETED` entries in alphabetical step-name
  order, not true execution order; `SagaInstance.steps()` carries no ordering signal. SC-003 is only fully met
  for one step per save.
- **Origin**: `specs/003-postgres-saga-persistence/research.md` §5.
- **Status**: closed by 004 (T020 to T022, T033, T038; verified by T048 and T059, `LifecycleHistoryTest` and
  `LifecycleHistoryPropertyTest`): the engine hands entries over in true completion order, storage numbers them in
  hand-over order, and the tiebreak is gone. The Postgres side is checked by the JDBC fake only (G-003-23).

### G-003-05: `timestamptz` precision is microseconds
- **Description**: `timestamptz` stores microseconds while `Instant` holds nanoseconds, so SC-001's
  "identical after restart" only holds at microsecond precision. Tests truncate to `MICROS`; the provider does
  not.
- **Origin**: `specs/003-postgres-saga-persistence/tasks.md` T009; spec.md SC-001.
- **Status**: open.

### G-003-06: SC-005 has no runnable check
- **Description**: SC-005 ("not the dominant cost of a saga step") is addressed only structurally (indexed
  association lookup); no test or benchmark measures it.
- **Origin**: `specs/003-postgres-saga-persistence/spec.md` SC-005; plan.md Performance Goals.
- **Status**: open.

### G-003-07: JSON type fidelity for `Object`-typed values
- **Description**: Without polymorphic typing, Jackson cannot restore Java types in `SagaInstance.state` and
  `SagaContextRecord.values`: a `Long` in the `int` range reads back as `Integer`, and `Instant`,
  `BigDecimal`, records, enums and POJOs are rejected on write. That is narrower than `SagaContext`'s "any
  non-structured value" scalar.
- **Origin**: `specs/003-postgres-saga-persistence/research.md` §9; tasks.md T005.
- **Status**: open. Noticed at 004 planning (`specs/004-saga-engine/research.md` §16): the canonical sagas hit it.
  `OrderProcessingSaga` stores a `BigDecimal` (`orderAmount`) and `CreateBookingSaga` a `Long` (`amount`, read back as
  `Long`) in `SagaContext`, so both would fail on `PostgresSagaContextStore` (rejected on write / type mismatch on
  read). 004's tests use in-memory stores only; the starter's first Postgres run will meet it.
  Met at 008 (2026-11-11): the starter's order fixture failed `handleOrderCreated` with "unsupported value type
  java.math.BigDecimal". The 008 fixtures and `saga-forge-example-spring` keep the amount as a `String`; the
  framework-free `saga-forge-example` still stores a `BigDecimal` and so cannot run on Postgres as written.

### G-003-08: `values` column name is an SQL keyword
- **Description**: `saga_context.values` uses an SQL keyword as a column name; quote it as `"values"` in the
  DDL and every statement if Postgres rejects it unquoted.
- **Origin**: `specs/003-postgres-saga-persistence/contracts/postgres-schema.md`; tasks.md T003.
- **Status**: closed (T013). Postgres 16 accepts it unquoted in the DDL, an `INSERT` column list and a
  `SELECT` (`SchemaTest`, T008), and in the `ON CONFLICT (saga_id) DO UPDATE SET values = EXCLUDED.values`
  upsert of `PostgresSagaContextStore` (`PostgresSagaContextStoreTest` scenario 5 takes the conflict path).
  `VALUES` is a non-reserved (column-name) keyword in Postgres, so no quoting is needed.

### G-003-09: JSONB cannot store U+0000
- **Description**: Postgres `jsonb` rejects the `\u0000` escape in strings and keys. `JsonCodec` accepts any
  `String`, so a `state`/`values` string or key containing U+0000 is not rejected with
  `IllegalArgumentException` before SQL runs (contracts/postgres-schema.md "Failure modes"); it would fail at
  the database as `UncheckedSqlException`. Not covered by a test.
- **Origin**: `saga-forge-storage-postgres/.../JsonCodec.java`; research.md §9 value set.
- **Status**: open.

### G-003-10: `JsonCodec` has no cycle detection
- **Description**: A self-referential `Map`/`List` in `state` or `values` makes `JsonCodec.encode*` recurse
  until `StackOverflowError` instead of failing with `IllegalArgumentException` naming the field.
- **Origin**: `saga-forge-storage-postgres/.../JsonCodec.java` (T006).
- **Status**: open.

### G-003-11: `testcontainers-junit-jupiter` declared but unused
- **Description**: T001 adds `org.testcontainers:testcontainers-junit-jupiter` (test scope), but T007 forbids
  `@Testcontainers`/`@Container` (jqwik does not run Jupiter extensions), so nothing uses it.
- **Origin**: `saga-forge-storage-postgres/pom.xml`; tasks.md T001, T007.
- **Status**: open.

### G-003-12: `SagaInstance` accepts null identity, status and timestamps
- **Description**: The `SagaInstance` compact constructor does not reject a `null` `sagaId`, `sagaType`,
  `status`, `createdAt` or `lastModifiedAt`. `PostgresStorageProvider.save` rejects them with
  `IllegalArgumentException` naming the field before any SQL runs (otherwise a `null` `status` would surface
  as a `NullPointerException` and a `null` `sagaId` as an `UncheckedSqlException`). Other `StorageProvider`s
  may differ; the core record or the `StorageProvider` Javadoc could make this uniform.
- **Origin**: `saga-forge-core/.../spi/SagaInstance.java`; `saga-forge-storage-postgres/.../SagaInstanceRows.java`
  (T010).
- **Status**: open.

### G-003-13: Re-save can change `sagaType` and `createdAt`
- **Description**: The `save` upsert overwrites every column, including `saga_type` and `created_at`, so a
  re-save of an existing `sagaId` with a different saga type or creation time is accepted. The planned
  forward-transition check (contracts/concurrency-control.md, T024/T025) covers completed steps and terminal
  status only, not these identity fields.
- **Origin**: `saga-forge-storage-postgres/.../PostgresStorageProvider.java` (T011);
  `specs/003-postgres-saga-persistence/contracts/concurrency-control.md`.
- **Status**: open. Confirmed by T024/T025: `requireForwardTransition` does not check `sagaType` or `createdAt`,
  so the gap stands.

### G-003-14: `findByAssociation` order depends on the database collation
- **Description**: `StorageProvider.findByAssociation` defines no order. The Postgres provider orders by
  `saga_id` under the database's default collation, so the order is deterministic per database but can differ
  between databases with different collations (and from the in-memory harness's insertion order).
- **Origin**: `saga-forge-storage-postgres/.../PostgresStorageProvider.java` (T011);
  `saga-forge-core/.../spi/StorageProvider.java`.
- **Status**: open.

### G-003-15: Derivation treats a step missing from the previous snapshot as `NOT_RUN`
- **Description**: data-model.md step 4 only names `NOT_RUN → COMPLETED`. `LifecycleHistoryDerivation` also
  emits `STEP_COMPLETED` for a step that is `COMPLETED` in `incoming` but has no entry in `previous.steps()`
  (decision taken at T018 so a completion is not lost). A step present in `previous` but missing from
  `incoming` produces no entry; whether that is a forward-transition violation is for T024/T025.
- **Origin**: `saga-forge-storage-postgres/.../LifecycleHistoryDerivation.java` (T018); data-model.md
  "Derivation algorithm" step 4.
- **Status**: derivation half closed by 004 (T021, T022: `LifecycleHistoryDerivation` replaced by
  `ForwardTransition.requireForwardTransition`); the forward-transition half stays as decided at 003 T024.

### G-003-16: The step-name tiebreak is code-unit order, not locale collation
- **Description**: The G-003-04 tiebreak sorts with `String.compareTo` (UTF-16 code units, case-sensitive, so
  `Zeta` sorts before `alpha`). research.md §5 says "alphabetical" without fixing the comparator; another storage
  module needs the same comparator to give the same order.
- **Origin**: `saga-forge-storage-postgres/.../LifecycleHistoryDerivation.java` (T018); research.md §5.
- **Status**: closed by 004 together with G-003-04: there is no comparator any more.

### G-003-17: Concurrent first saves fail with `UncheckedSqlException` until T025
- **Description**: Two concurrent first saves of one new `sagaId` both find no row to lock and both derive
  `CREATED` at `sequence_number` 0. The second upsert waits for the first, then updates; its history insert then
  violates the `(saga_id, sequence_number)` PK and the save fails as `UncheckedSqlException` (no data is
  corrupted). T025's `RETURNING (xmax = 0)` check is meant to turn this into `ConcurrentSagaUpdateException`.
- **Origin**: `saga-forge-storage-postgres/.../PostgresStorageProvider.java` (T019); tasks.md T021, T025.
- **Status**: closed (T025). When no previous row was read but the upsert's `RETURNING (xmax = 0) AS inserted`
  reports an update, `save` throws `ConcurrentSagaUpdateException` before the history insert and the transaction
  rolls back. Not yet run against a database: T032 must see `ConcurrencyControlTest.concurrentFirstSaves` pass
  (see G-003-22).

### G-003-18: Non-terminal status changes are not recorded in the history
- **Description**: `SagaLifecycleEventKind` has no kind for `RUNNING` or `COMPENSATING`, so a status change to
  either (e.g. `CREATED → RUNNING`, `RUNNING → COMPENSATING`) adds no history row. FR-007 lists only creation,
  step completion and terminal outcomes; compensation semantics belong to a separate spec.
- **Origin**: `saga-forge-core/.../spi/SagaLifecycleEventKind.java` (T017); data-model.md "Derivation
  algorithm" step 5.
- **Status**: open.

### G-003-19: A terminal instance's `outcome`/`failure` can change on re-save
- **Description**: `requireForwardTransition` keeps a terminal status fixed but does not compare `outcome` or
  `failure`, so a `COMPLETED` instance re-saved with a different `outcome` (or a `FAILED` one with a different
  `failure`) is accepted. contracts/concurrency-control.md claims they "can't change" because `SagaInstance`'s
  constructor ties them to the status, but the constructor only ties their presence, not their value. The
  derivation adds no history row for it either (status unchanged).
- **Origin**: `saga-forge-storage-postgres/.../LifecycleHistoryDerivation.java` (T024);
  contracts/concurrency-control.md "Forward transition".
- **Status**: open. The contract's wording should be corrected at T033.

### G-003-20: Non-terminal status order is not enforced
- **Description**: The forward-transition check accepts any non-terminal status change, including regressions
  such as `RUNNING → CREATED` or `COMPENSATING → RUNNING`. The contract only lists forward moves as allowed and
  does not forbid backward ones.
- **Origin**: `saga-forge-storage-postgres/.../LifecycleHistoryDerivation.java` (T024);
  contracts/concurrency-control.md "Forward transition".
- **Status**: open.

### G-003-21: The locked read's associations may be from before the winner's commit
- **Description**: `LOCK_PREVIOUS` reads associations through a scalar subquery on `saga_association` and locks
  only the `saga_instance` row (`FOR UPDATE OF i`). Under `READ COMMITTED`, a save that waited on the lock gets
  the winner's new instance row (EvalPlanQual re-check), but the subquery is evaluated against the statement's
  original snapshot, so `previous.associations()` can be the pre-winner set. Harmless today, because neither
  `requireForwardTransition` nor `derive` reads associations. It must be fixed (e.g. re-read associations in a
  second statement after the lock) before any check uses them, such as a fix for G-003-02. Reasoned from
  Postgres semantics, not observed.
- **Origin**: `saga-forge-storage-postgres/.../PostgresStorageProvider.java` `LOCK_PREVIOUS` (T019, T025).
- **Status**: open. Since 004 it also applies to `findByIdAndLock` (T074, Javadoc): after a wait, the associations
  read may predate the winner's commit; harmless under the engine, which never changes associations after creation.
  Container test `ConcurrencyControlTest.findByIdAndLockAfterWaitReadsWinnersCommit` added (T081), not yet run.

### G-003-22: First-save race detection relies on `xmax = 0`, an implementation detail
- **Description**: T025 detects a lost concurrent first save with `RETURNING (xmax = 0) AS inserted` on the
  `INSERT ... ON CONFLICT DO UPDATE`. That the updated row version carries a non-zero `xmax` (the upserting
  transaction's lock, carried onto the new version) is Postgres behavior widely relied on but not documented;
  a future Postgres version could change it. Not verified in this phase (no container run).
- **Origin**: `saga-forge-storage-postgres/.../PostgresStorageProvider.java` `UPSERT_INSTANCE` (T025).
- **Status**: open. T032 must verify `ConcurrencyControlTest.concurrentFirstSaves` (20 repetitions) passes on
  `postgres:16-alpine`; a failure there showing `UncheckedSqlException` (history PK clash) means the flag read
  `true` on the update path.

### G-003-23: The container-backed suites have not been run against a database since US3
- **Description**: Every test class that uses `PostgresTestSupport` (`SchemaTest`, `PostgresStorageProviderTest`
  with its nested `RoundTrip` and `Atomicity`, `PostgresSagaContextStoreTest`, `LifecycleHistoryTest`,
  `ConcurrencyControlTest`) compiles but has not run against Postgres since US3. The US4 tests
  (`Atomicity`, T020; `ConcurrencyControlTest`, T021) never ran at all, and the US1 to US3 suites were not re-run
  after T024/T025 changed `PostgresStorageProvider.save`. The user then gave up on Testcontainers testing: T032
  ran unit tests only, excluding these classes on the command line (G-003-27). The expected outcomes are
  reasoned from Postgres `READ COMMITTED` semantics: a second `save` blocks on `SELECT ... FOR UPDATE OF i`,
  then reads the winner's committed row and fails the forward-transition check (scenario 11) or passes it with
  no new history (scenario 12); a losing concurrent first save waits on the `saga_id` unique index, takes the
  `DO UPDATE` path and is rejected (G-003-22). Unverified as a result:
  - the `RETURNING (xmax = 0)` first-save race detection (G-003-22), and therefore the closure of G-003-17
    (`ConcurrencyControlTest.concurrentFirstSaves`);
  - that Postgres accepts `FOR UPDATE OF i` with the `jsonb_object_agg` scalar subquery in the select list, and
    what that subquery reads after a lock wait (G-003-21);
  - atomicity of a failed `save()` (`PostgresStorageProviderTest$Atomicity`, scenario 10);
  - stability of the concurrency suite: the three `@RepeatedTest(20)` methods with no lock-wait timeout or
    flakiness (scenarios 11 and 12);
  - the US1 to US3 suites against the post-T025 `save`.
- **Origin**: `specs/003-postgres-saga-persistence/tasks.md` T020, T021, T025, T032; user decision at T032 to
  give up on Testcontainers testing.
- **Status**: closed 2026-11-09: `mvn -B -pl saga-forge-storage-postgres -am clean verify -Pcontainer-tests` ran
  every container-backed class, including `ConcurrencyControlTest` and the 004/005/006 additions, green against
  Postgres (186 tests), during `specs/006-saga-compensation`. The text below is kept as the record of what was
  unverified until then.
- **Previous status**: open. Closing it needs a run of the container-backed classes on `postgres:16-alpine` (or an
  equivalent real Postgres) with all of them passing. Added or changed by 004 and not yet run: T023 (tags and the
  write-contract update of `SchemaTest`, `PostgresStorageProviderTest` with `$RoundTrip` and `$Atomicity`,
  `PostgresSagaContextStoreTest`, `LifecycleHistoryTest`, `ConcurrencyControlTest`), T063
  (`JoinedTransactionContainerTest`: `joinedSaveCommitsWithClientWrite`, `joinedSaveRollsBackWithClientWrite`,
  `contextStoreWriteSurvivesJoinedRollback`, `withoutTransactionKeepsOwnTransaction`) and T081
  (`ConcurrencyControlTest`: `findByIdAndLockBlocksSecondTransactionUntilCommit`,
  `findByIdAndLockAfterWaitReadsWinnersCommit`, `findByIdAndLockDoesNotBlockContextStoreWrite`,
  `historyNumbersContinueUnderLock`). The engine adaptation is otherwise verified by the JDBC fake only
  (`JdbcTransactionBoundaryTest`, `PostgresStorageProviderJoinTest`, `PostgresStorageProviderLockTest`); the
  hand-off is in `specs/004-saga-engine/quickstart.md` "Container tests for the user to run" (T112).

### G-003-24: No query API over lifecycle history
- **Description**: `saga_lifecycle_history` is write-only from the SPI's point of view: no `StorageProvider`
  method returns `SagaLifecycleEntry` values, so history is readable only by inspecting the data store directly
  (FR-012). A programmatic query API belongs to a future observability feature.
- **Origin**: `specs/003-postgres-saga-persistence/spec.md` FR-012; plan.md "Carried forward".
- **Status**: closed by `specs/015-saga-operations` (2026-11-26): `StorageProvider.history(sagaId)` reads the lifecycle history, exposed as `SagaOperations.history` and in the `sagas` endpoint. Was: open (deferred by design).

### G-003-25: The host applies the schema; no migration tool
- **Description**: `saga-forge-storage-postgres` ships `schema.sql` as a classpath resource but neither creates
  nor migrates the schema; the host applies it with whatever schema management it already uses. A future schema
  change has no shipped migration path.
- **Origin**: `specs/003-postgres-saga-persistence/research.md` §7; `saga-forge-storage-postgres/.../package-info.java`.
- **Status**: closed by 018 (2026-11-27): versioned Flyway migrations V1 to V5 under Saga Forge's own history table,
  `PostgresSchemaValidator`, and the starter's `initialize-schema=migrate`/`validate` (`specs/018-versioned-schema-migrations`).

### G-003-26: `DataSource` and pool wiring belong to the starter
- **Description**: `PostgresStorageProvider` and `PostgresSagaContextStore` take a caller-supplied `DataSource`
  and create or configure no connection pool. Detecting the datastore and wiring a `DataSource`/pool is the
  Spring Boot starter's job, which does not exist yet.
- **Origin**: `specs/003-postgres-saga-persistence/research.md` §7; plan.md "Carried forward".
- **Status**: closed by 008 (2026-11-12): the starter builds Postgres storage over the application's `DataSource`
  bean, which Spring Boot's own auto-configuration creates and pools; the starter configures no pool of its own.

### G-003-27: A plain `mvn test` still runs the container suites
- **Description**: Nothing separates the container-backed test classes (G-003-23) from the unit tests: there is
  no JUnit tag, Maven profile, surefire exclusion in `saga-forge-storage-postgres/pom.xml`, or naming
  convention such as `*IT` with failsafe. A plain `mvn test` at the root therefore runs them and would start a
  Postgres container (or fail without a container runtime). The unit-only run depends on a command-line
  exclusion: `-Dsurefire.failIfNoSpecifiedTests=false
  -Dtest='!SchemaTest,!PostgresStorageProviderTest*,!PostgresSagaContextStoreTest,!LifecycleHistoryTest,!ConcurrencyControlTest'`
  (surefire 3.2.5), which must be kept in step with any new container-backed class by hand.
- **Origin**: `saga-forge-storage-postgres/pom.xml`; `specs/003-postgres-saga-persistence/tasks.md` T032.
- **Status**: closed by 004 (T001, T002): the container classes carry `@Tag("container")`, the module excludes the
  group by default (`${saga.excludedTestGroups}`), and `-Pcontainer-tests` runs them.

## Engine (future feature)

### G-ENG-01: Instance-first write order
- **Description**: The engine's unit of work must persist (and commit) the saga instance with
  `StorageProvider.save` before the first `SagaContextStore.save` for that `sagaId`; Postgres enforces it with
  the `saga_context` FK. 002's `SagaTestHarness` does the opposite: `HarnessSagaLifecycle.start` saves the
  instance inside the first unit of work (restored on rollback) while `HarnessSagaContext` writes context
  through to `InMemorySagaContextStore` immediately. The `SagaContextStore` Javadoc does not state the rule yet.
- **Origin**: `specs/003-postgres-saga-persistence/research.md` §8;
  `saga-forge-core/src/test/java/io/github/gkosharovdev/sagaforge/core/execution/harness/HarnessUnitOfWork.java`,
  `HarnessSagaContext.java`.
- **Status**: closed by 004 (T014 `SagaContextStore` Javadoc; T039 creation write in its own transaction before
  the first unit of work; verified by `SagaRuntimeHappyPathTest`, `FailurePositionTest`).

### G-ENG-02: Placement of `SagaLifecycleEntry` in `core.spi`
- **Description**: `SagaLifecycleEntry`/`SagaLifecycleEventKind` live in `saga-forge-core`'s `spi` package, but no
  SPI method accepts or returns them; only `saga-forge-storage-postgres` internals use them, and the derivation
  semantics (tiebreak, first-save rules) live in that module. Options: move them into the storage module; move
  the pure derivation into core next to them; or let the engine produce entries and pass them to storage. The
  user chose to leave them as is until the engine feature clarifies who produces lifecycle transitions.
- **Origin**: `specs/003-postgres-saga-persistence/research.md` §1, §2; user decision, 2026-11-05.
- **Status**: closed by 004 (T008 to T022): the entries stay in `core.spi`, are produced by the engine and handed
  over through `StorageProvider.save(instance, entries)`; `sequenceNumber` is removed; Postgres maps entries with the
  concrete `LifecycleEntryRows`.

### G-ENG-03: `PostgresStorageProvider.save` cannot join the host's transaction
- **Description**: `docs/architecture.md` "Truthful state and transaction boundaries" requires aggregate changes,
  step records, status and outcome to commit together in the host's local transaction. `PostgresStorageProvider`
  takes its own `Connection` from the `DataSource` and commits it itself, so an engine cannot enlist the instance
  write in the same transaction as the client's aggregate writes. The engine's transaction SPI must define how a
  storage provider obtains the ambient connection (e.g. a connection supplier bound by the engine or Spring's
  `DataSourceUtils`), and 003's provider must be adapted. `PostgresSagaContextStore` keeps its own connection by
  design (research.md §6).
- **Origin**: `saga-forge-storage-postgres/.../PostgresStorageProvider.java` `inTransaction`;
  `specs/002-transactional-step-sequence/research.md` §9 (transaction SPI deferred to the engine).
- **Status**: closed by 004 (T007, T054, T055): `TransactionBoundary`/`LocalTransaction` in core,
  `JdbcTransactionBoundary` and the joining `PostgresStorageProvider(DataSource, TransactionBoundary)` in the
  Postgres module, checked with the JDBC fake (T060 to T062). Database verification stays under G-003-23
  (`JoinedTransactionContainerTest`, not run).

### G-ENG-04: `EventDispatcher` and `SagaLifecycle` Javadoc give event routing to the transport
- **Description**: `EventDispatcher` says implementations "must route events to the correct saga instance based on
  association property correlation" and that a matching `@StartSaga` event "may" create an instance;
  `SagaLifecycle` says "`EventDispatcher` resolves which instance an incoming event correlates to". 002's
  contracts/saga-unit-of-work.md has the engine resolve instances through `StorageProvider.findByAssociation`, and
  004 gives routing to the engine behind an inbound entry point, leaving the dispatcher outbound only. The
  `StorageProvider` Javadoc's "the engine persists instance state on every state transition" also predates the
  per-unit-of-work commit.
- **Origin**: `saga-forge-core/.../spi/EventDispatcher.java`, `.../lifecycle/SagaLifecycle.java`,
  `.../spi/StorageProvider.java`; `specs/004-saga-engine/spec.md` FR-001, FR-003.
- **Status**: closed by 004 (T014, T015): `EventDispatcher` is documented outbound only, and the `SagaLifecycle`
  Javadoc gives instance resolution to the engine behind `EventReceiver`.

### G-ENG-05: A crash after the creation write strands a `CREATED` instance
- **Description**: The engine commits a new instance as `CREATED` before its first unit of work (004 FR-012,
  G-ENG-01). If the process stops before that unit of work finishes, the instance stays `CREATED` with no step run,
  and a redelivered start event is rejected as a duplicate (001 FR-006), so nothing ever resumes it. Needs a
  recovery rule (for example resuming a `CREATED` instance whose first unit of work never committed), which
  overlaps with the idempotency work of the Kafka feature.
- **Origin**: `specs/004-saga-engine/spec.md` FR-012, Edge Cases.
- **Status**: closed by `specs/015-saga-operations` (2026-11-26): a redelivered start event adopts a stranded `CREATED` instance (`START_RECOVERED`), and a sweep reports it after `abandonmentAge` or, with `AbandonedStartPolicy.FAIL`, ends it `FAILED`. Without a redelivery the instance stays `CREATED` and is reported (G-015-07). Was: open (not addressed by 004). The 004 plan adds a consequence (`specs/004-saga-engine/research.md` §3,
  §6): an event for a non-start step that reaches a still-`CREATED` instance is reported `NOT_HANDLED` (so a
  non-start step never runs before the start step in the cross-process window), which means every later event for a
  stranded instance is `NOT_HANDLED` too.

### G-ENG-06: `SagaInstance.state` is never populated
- **Description**: `SagaInstance.state` is documented as the "serialized fields of the saga class itself", but the
  harness always writes `Map.of()` and 004 treats a saga's other fields as injected dependencies, creating a fresh
  saga object per unit of work, so the field stays empty. Either give it a use (with the serialization limits of
  G-003-07) or drop it.
- **Origin**: `saga-forge-core/.../spi/SagaInstance.java`; `HarnessSagaLifecycle.start`;
  `specs/004-saga-engine/spec.md` Assumptions "Saga objects".
- **Status**: open. Javadoc done in 004 (T015: `SagaInstance.state` "reserved, not populated"; the engine writes
  `Map.of()`); the use-or-drop decision remains.

### G-ENG-07: Events are lost if the process stops between commit and dispatch
- **Description**: 004's default after-commit outbox (`ImmediateDispatchOutbox`, called `DispatchingEventHandoff` until 007) is at-most-once: a committed unit of work's buffered
  events go to `EventDispatcher` right after the commit, and are lost if the process stops in between. The saga
  state stays committed and nothing redelivers them. 004 defines the `Outbox` SPI (called `EventHandoff` until 007) as an outbox-ready contract (which
  events, recording order, unit-of-work identity plus saga type and id, and the option to receive the events
  inside the unit of work's transaction) so that a transactional outbox can close the window without changing
  the engine.
- **Origin**: `specs/004-saga-engine/spec.md` FR-030, Edge Cases "Crash between commit and handoff",
  Assumptions "Delivery guarantee"; user decision, 2026-11-06.
- **Status**: closed for hosts using the in-memory transport (specs/007: an `IN_TRANSACTION` outbox over a durable
  message store, relayed at least once); still open with the default `ImmediateDispatchOutbox`, and for Kafka until that
  feature reuses the log.

### G-ENG-08: Concurrent duplicate starts across processes are not prevented
- **Description**: 004 guarantees at most one active instance per saga type and association value within one
  process only. A start event handled after another process's creation write committed is rejected as a
  duplicate, but two start events with the same association value handled concurrently in different processes
  can each start an instance. 004 adds no storage-level uniqueness rule for it.
- **Origin**: `specs/004-saga-engine/spec.md` FR-027, Edge Cases "Duplicate start", Assumptions "Duplicate
  starts across processes"; user decision, 2026-11-06.
- **Status**: open until the Kafka feature's delivery and deduplication work addresses it. Narrowed 2026-11-26 by 013:
  with the in-memory transport every start event is delivered by the one active relay, so the in-process check covers
  concurrent starts from several instances (013 FR-017, `MultiInstanceAcceptanceTest`). Still open for the short
  overlap where a deposed leader finishes an in-flight start while the new leader delivers another start event with
  the same association value, and for transports without a single relay.

### G-ENG-09: JDBC transaction support lives in the Postgres module
- **Description**: The 004 plan puts `JdbcTransactionBoundary` (a `TransactionBoundary` over a `DataSource`) and the
  joining logic in `saga-forge-storage-postgres`. The MySQL module, and a JDBC outbox in the Kafka feature, need the
  same code; either it is duplicated or extracted into a shared JDBC support module (which would also be the home for
  a shared `<T, R>` row mapper, research §4a).
- **Origin**: `specs/004-saga-engine/research.md` §2, §4a.
- **Status**: open (decide at the MySQL or Kafka feature).

### G-ENG-10: Cross-process window between rollback and the `FAILED` write
- **Description**: After a unit of work rolls back, its storage lock is released before the separate `FAILED` write
  locks the instance again. Another process can run a unit of work on the same instance in between. The `FAILED`
  write then marks an instance that has moved on, or finds it terminal and records nothing (logged as
  `saga.instance.failedNotRecorded`). The in-process lock closes the window within one engine only.
- **Origin**: `specs/004-saga-engine/research.md` §7; spec FR-011, FR-024.
- **Status**: open.

### G-ENG-11: Lock mode and hold time of the unit-of-work lock
- **Description**: The engine holds the storage lock (`findByIdAndLock`) for the whole unit of work, including handler
  calls to external systems, and defines no lock timeout (a host `lock_timeout` surfaces as a storage error raised to
  the transport). In Postgres the lock must be `FOR NO KEY UPDATE`: `PostgresSagaContextStore` writes on its own
  connection during the unit of work, and its `saga_context` FK check takes `FOR KEY SHARE`, which `FOR UPDATE` would
  block, hanging the unit-of-work thread on its own lock with no deadlock detection. Reasoned from the Postgres
  lock-conflict table; not run (G-003-23).
- **Origin**: `specs/004-saga-engine/research.md` §3, §15.
- **Status**: open. Implemented in 004 T074 (`FOR NO KEY UPDATE OF i` in `findByIdAndLock` and in `save`); the
  reasoning is not verified against Postgres. Container test `ConcurrencyControlTest.findByIdAndLockDoesNotBlockContextStoreWrite`
  added (T081), not yet run.
- **Remark (013, 2026-11-26)**: with several instances this row lock, not the in-process lock, is what keeps two units
  of work on one instance apart across JVMs. The 013 container suites (`MultiInstanceAcceptanceTest`,
  `MultiInstanceDeadlineContainerTest`) run two runtimes over one Postgres with the lock in place and pass; they do not
  force two instances into the same instance at the same moment, so the hold-time and timeout questions stay open.

### G-ENG-12: Entry point called inside an active host transaction
- **Description**: Spec FR-007 covers calls from an outbox and from a running unit of work, not a call made while the
  host's own transaction is active on the thread (for example a synchronous transport invoked from a
  `@Transactional` method). The 004 `TransactionBoundary.begin()` never joins: it suspends the host transaction or
  throws, per implementation. The Spring starter and the in-memory transport must choose (for example deliver after
  the host commits).
- **Origin**: `specs/004-saga-engine/research.md` §2, §16; contracts/transaction-boundary.md.
- **Status**: open (starter feature).

### G-ENG-13: Two executable models of the 002 contract
- **Description**: The 004 plan keeps the 002 `SagaTestHarness` unchanged in `saga-forge-core` test sources and proves
  engine parity with differential tests through core's test-jar. Once the engine is the reference, the harness and its
  tests could be retired or reduced, and the 002 fixtures moved next to the engine tests.
- **Origin**: `specs/004-saga-engine/research.md` §8.
- **Status**: open.

### G-ENG-14: Test-double participants have no transaction isolation
- **Description**: `InMemoryTransactionBoundary` (engine test support) snapshots each registered `Snapshottable`
  participant at `begin` and restores the whole participant at `rollback`. Participants are shared fixture objects, so
  concurrent transactions see each other's uncommitted aggregate changes, and a rollback on one thread can undo a change
  another thread already committed. Only `TransactionalInMemoryStorageProvider` isolates (per-transaction buffers).
  Concurrency tests (US4, SC-003/SC-012) must not assert aggregate state across concurrently rolled-back units of work,
  or must give each instance its own participant.
- **Origin**: `saga-forge-runtime/src/test/.../engine/support/InMemoryTransactionBoundary.java` (004 T024).
- **Status**: open (test-scaffolding limitation; documented in the class Javadoc).

### G-ENG-15: `SagaHandlingResult` enforces only part of the data-model rules
- **Description**: The record's compact constructor enforces the rules 004 T008 names (`sagaType`/`outcome` non-null,
  `outcomeStep` iff `COMPLETED`, `failure` iff `FAILED`, `handoffFailures` rules). It does not enforce the other
  data-model.md "SagaHandlingResult" rules: `sagaId` `null` for `UNMATCHED`/`DUPLICATE_START`, `started` only with a
  committed creation write, `unitOfWorkId` non-null iff a unit of work ran. The last cannot be decided from `outcome`
  alone (`NOT_HANDLED` has a unit of work after a conflict, none for a still-`CREATED` instance), so the engine is
  responsible for them and the US1/US4 tests must check them.
- **Origin**: `saga-forge-core/.../spi/SagaHandlingResult.java` (004 T008); `specs/004-saga-engine/data-model.md`.
- **Status**: open.

### G-ENG-16: Public "not API" types in `engine.internal`
- **Description**: `SagaRuntime` lives in `engine` and the runtime in `engine.internal`, so the runtime cannot be
  package-private end to end. tasks.md and plan.md do not say how to cross the package boundary. US1 makes exactly
  four internal types public, each documented "Not API": `EngineRuntime` (composition root: `assemble`, `receive`,
  `commandGateway`, `eventPublisher`, `sagaTypes`, `needsHandlerInstances`), `EngineSettings` (parameter object of
  the builder's plug-ins), `TimeAndIdentity` (clock and id suppliers) and `Diagnostics` (constructor and the two
  startup methods). Everything else is package-private. US1 also adds two package-private files tasks.md does not
  list: `UnitOfWork` (the interface both units of work implement, so the gateway can report failures) and
  `LocalTransactions` (rollback-if-still-active on failure paths). A JPMS `module-info` (exporting only `engine`)
  would hide the public internals.
- **Origin**: 004 T042; `saga-forge-runtime/src/main/java/.../engine/internal/`.
- **Status**: open (decide when the starter or a `module-info` is added; T094 `StartupChecks` will need the same
  treatment if `SagaRuntime` calls it directly).

### G-ENG-17: US1 transitional behavior closed by later 004 phases
- **Description**: After US1 the engine still: rethrows any unit-of-work failure from `receive` after rolling back,
  with no `FAILED` write (T051–T053); lets a storage or creation-write failure stop the fan-out instead of raising
  `EventHandlingException` (T053); takes no in-process instance or duplicate-start lock (T071–T073); treats a
  `SagaConcurrencyConflictException` like any failure (T073); calls the handoff after commit whatever its
  `timing()` (an `IN_TRANSACTION` handoff therefore runs outside the transaction) and lets an `AFTER_COMMIT` handoff
  failure propagate from `receive`/`send` after the commit (T084, T085); has no reentrancy guard (T083, T086); and
  runs no engine startup checks (T094, T095).
- **Origin**: 004 T036, T038, T039, T042.
- **Status**: closed by 004: the failure path by T052/T053, locks and the conflict path by T072/T073, handoff
  timings and reentrancy by T084 to T086, and the engine startup checks by T094/T095.

### G-ENG-18: Checked exceptions from client code are wrapped by the engine
- **Description**: `Reflection.invoke`/`construct` rethrow a client `RuntimeException` or `Error` unchanged but wrap
  a checked exception once in `java.lang.reflect.UndeclaredThrowableException` (no sneaky throw in production code).
  The 002 harness rethrows the checked exception itself, so for a step or handler that throws a checked exception
  the engine's `SagaFailure.causeType` (once US2 records it) is `UndeclaredThrowableException` where the harness
  reports the checked type. No spec rule decides which one `SagaFailure` should name.
- **Origin**: 004 T029; `saga-forge-core/src/test/.../execution/harness/HarnessReflection.java`.
- **Status**: open (differential tests must avoid checked exceptions, or US2 decides to unwrap for `SagaFailure`).

### G-ENG-19: Model members are discovered on the declaring class only
- **Description**: The engine discovers `@SagaStep`, `@CommandHandler`, `@AggregateLoader` and `@AggregateSaver`
  members with `getDeclaredMethods`/`getDeclaredConstructors`, as `ReflectiveAnnotationScanner` validates them; the
  002 harness walks superclasses. An annotated member inherited from a superclass is neither validated nor run.
  Fields (`@SagaId`, `SagaContext`, `CommandGateway`, `@AggregateIdentifier`, association properties) are still
  looked up through the class hierarchy.
- **Origin**: 004 T029, T030, T034, T035.
- **Status**: open (no spec rule on inherited saga or handler members).

### G-ENG-20: Interpretations made by the US1 runtime
- **Description**: Choices where the contracts are silent or loose: (a) a `SagaObjectProvider` result is accepted if
  it is an instance of the saga class (subclass proxies pass), while contracts/host-plugins.md says "exactly
  `sagaType`"; (b) handler, loader and saver hosts are asked from `HandlerInstanceProvider` on every use, as the
  harness does, not memoized after the first use; (c) `saga.startup.refused` logs the count line, then one line per
  error as `saga.startup.refused error=<text>`; (d) a `registerSagaType` failure refuses the engine at the first
  rejected saga type, without trying the rest; (e) an unresolvable handler parameter is named `#<1-based position>
  <SimpleType>`, reading engine-startup.md's `#2 Clock` as 1-based; (f) `SagaRuntimeStartupException`'s message is a
  header line, then one error per line.
- **Origin**: 004 T031, T035, T038, T041, T042.
- **Status**: open (confirm or change in the US1 tests or US6).

### G-ENG-21: `SagaObjectProvider.supports` is asked per unit of work, not at engine start
- **Description**: The US1 unit of work called `SagaObjectProvider.newInstance` for every saga type, whether or not
  `supports` accepted it, contrary to the SPI Javadoc. Fixed in 004 T052: a unit of work now uses the provider only if
  `supports(type)` is true, else the no-argument constructor. The SPI says `supports` is called once at engine start;
  until US6 (T095) resolves the provider per saga type at `start()`, it is asked at the start of every unit of work.
  `supports` is side-effect free by contract, so the only cost is the repeated call.
- **Origin**: 004 T038 (found while writing T056's `FailureSagaObjects`).
- **Status**: resolved in 004 T094/T095. `start()` asks `supports` once per saga type and refuses a type the
  registered provider does not support (contracts/engine-startup.md); a unit of work then calls `newInstance`
  without asking again. The per-unit-of-work `supports` filter of T052 was removed. With a provider registered,
  there is no fallback to the no-argument constructor.

### G-ENG-22: `identicalConcurrentSaves` no longer checks history de-duplication
- **Description**: 003's `ConcurrencyControlTest.identicalConcurrentSaves` checked that two identical concurrent
  saves left one set of history rows, because storage derived history from snapshots and an unchanged snapshot
  derived nothing. Since 004 storage records exactly the entries it is handed; the test now hands none (T023), so it
  checks the snapshot outcome only. Two identical saves that each hand the same entries would store them twice:
  storage does not de-duplicate, it relies on the engine's lock (`findByIdAndLock`) to keep a second unit of work
  from producing the same entries.
- **Origin**: 004 T023.
- **Status**: open (accepted: the engine never hands the same entries twice; a non-engine caller could).

### G-ENG-23: The 002 harness's `InMemoryStorageProvider.findByIdAndLock` does not lock
- **Description**: The harness double in `saga-forge-core` test sources implements `findByIdAndLock` as `findById`:
  it neither requires an active transaction nor locks. The harness is single-threaded and runs no engine, so nothing
  depends on it; the engine's concurrency tests use `TransactionalInMemoryStorageProvider`, which locks. A future test
  that runs the engine over the harness double would silently lose serialization.
- **Origin**: 004 T018.
- **Status**: open (documented in its Javadoc; not used by any engine test).

### G-ENG-24: An event a step of the recording instance ran is not handed to other saga types
- **Description**: `SagaUnitOfWork.buffered()` hands the outbox only the recorded events no step of the owning
  instance ran in process. An event that continues its own saga (for example `OrderCompletedEvent`, which ends
  `OrderProcessingSaga`) therefore never reaches another saga type with a step for the same event class (a
  `FulfilmentSaga` starting on it): the event is consumed in process and not dispatched. 004's fan-out rule (research
  §16, "for each saga type ... with a step for the event's class") applies only to events that come through the
  transport or the `EventPublisher`. Since 008 the batch's `recordedEvents` does carry the event, so an outbox that
  observes recorded events (the starter's application-event publishing) sees it, but the transport does not.
- **Origin**: 008 T019 (`RuntimeAssemblyContainerTest`, 2026-11-11); the test's second saga listens to an event of
  its own (`OrderReadyToShipEvent`) instead.
- **Status**: closed, 2026-11-26 (`specs/014-publish-once`, Property 47). `UnitOfWork.buffered()` also hands on a
  recorded event a step of the owning instance ran when another saga type has a step for it (`EventSubscriptions`);
  core's `EventReceiver.receive(event, sourceSagaId)` (default method) lets the transport name the recording instance,
  which the router leaves out when its step for the event is `COMPLETED`. The relay and the fixture deliver with the
  stored `sourceSagaId`. Tests: `RecordedEventFanOutTest` (jqwik), `EventRouterSourceTest`,
  `TransportAcceptanceSuite.recordedEventFansOut`, `RecordedEventFanOutFixtureTest`, `CorrelationTest`. With
  `ImmediateDispatchOutbox` see G-014-04.

## Dependency alignment with Spring Boot 4.1.2 (future starter feature)

Noted only; nothing is bumped until the starter feature decides.

### G-DEP-01: JUnit 5 vs Boot-managed JUnit 6
- **Description**: Root `junit.version` is `5.11.4`; Spring Boot 4 manages JUnit 6.
- **Origin**: root `pom.xml` `<junit.version>`.
- **Status**: open.

### G-DEP-02: mysql-connector-j version
- **Description**: `mysql-connector-j` is `9.1.0`; Boot 4.1.2 manages `9.7.0`.
- **Origin**: `saga-forge-storage-mysql/pom.xml`.
- **Status**: open.

### G-DEP-03: mongodb-driver-sync version
- **Description**: `mongodb-driver-sync` is `5.3.1`; Boot 4.1.2 manages `5.8.1`.
- **Origin**: `saga-forge-storage-mongodb/pom.xml`.
- **Status**: open.

### G-DEP-04: kafka-clients version
- **Description**: `kafka-clients` is `3.9.0`; align with the Boot 4.1.2-managed version (not checked here).
- **Origin**: `saga-forge-transport-kafka/pom.xml`.
- **Status**: open.

## 002-transactional-step-sequence

### G-002-01: `@ReadModel` documented but not implemented
- **Description**: `docs/architecture.md` "Status at a glance" lists `@ReadModel` in the implemented annotation
  model, but `saga-forge-core` has no `ReadModel.java`. AGENTS.md's Module Map correctly omits it.
- **Origin**: `docs/architecture.md` "Status at a glance" (annotation model row).
- **Status**: closed (003 T027). Verified no `ReadModel.java` exists anywhere in the repository and removed
  `@ReadModel` from the annotation-model row. Other `@ReadModel` mentions in architecture.md remain (G-002-04).

### G-002-04: architecture.md still presents `@ReadModel` as an existing annotation
- **Description**: With no `ReadModel.java` in `saga-forge-core`, the "jMolecules consideration" section says
  Saga Forge's own markers "(`@DomainEvent`, `@Command`, `@ReadModel`) already play a similar role" and that core
  "should keep its own `@DomainEvent`/`@Command`/`@ReadModel` annotations", and the Vocabulary entry for
  Projection says read-model types "are marked `@ReadModel`". The "downstream policies" mentions read as target
  design and are fine. Either add the annotation through a spec or reword these as future.
- **Origin**: `docs/architecture.md` "jMolecules consideration", "Vocabulary" (Projection); noticed at 003 T027.
- **Status**: closed, 2026-11-27 (016 T059): the section became "Vocabularies of domain markers" and every `@ReadModel`
  mention, the Projection entry included, reads as a possible future addition; the constitution's Principle II no longer
  lists it (PATCH, 016 T065).

### G-002-02: README core row misses the 002 contracts
- **Description**: The `saga-forge-core` row of README.md's Modules table lists only the annotations, SPI
  (`StorageProvider`, `EventDispatcher`), `SagaContext`/`SagaLifecycle` and the scanner, not the 002 contracts
  listed in AGENTS.md "Current Status".
- **Origin**: `README.md` Modules table.
- **Status**: closed (003 T028). The core row now lists the scanner's `validateAll` → `ValidationReport`,
  `CommandGateway`, `DomainEvents`/`EventPublisher` and the SPI additions (`SagaContextStore`,
  `AggregateResolver`, `HandlerInstanceProvider`, `SagaInstance` step records, and 003's `SagaLifecycleEntry`).

### G-002-03: 002 verification tasks marked complete without running
- **Description**: 002 tasks T041 to T044 (root `mvn -B test`, SC-005 search, pom diff, quickstart walk) were
  marked complete by user decision without being executed; the 002 tests are to be run later. The superseded
  banners on `docs/Saga_*.md` (part of T042) are present.
- **Origin**: `specs/002-transactional-step-sequence/tasks.md` T041 to T044.
- **Status**: open.

### G-002-05: `.kiro/specs/*/design.md` lag the current core contracts
- **Description**: `.kiro/specs/saga-forge-framework/design.md` still shows the pre-002 `SagaInstance` (no
  `steps`/`StepRecord`, `outcome`, `failure`) and no `SagaContextStore`; `.kiro/specs/saga-context-lifecycle/design.md`
  describes a `ThreadLocal`-based `SagaLifecycle.setContext`/`registerProperty` and `SagaContext.getProperty` API with
  progress-state records in `SagaInstance.state`, none of which exists in `saga-forge-core` (which has
  `getState`/`putState`/`updateStateAttribute` and `SagaContextRecord`). AGENTS.md calls these docs "accurate". Not
  caused by 003; 003 changes none of their properties or Error Handling rows (T029).
- **Origin**: `.kiro/specs/saga-forge-framework/design.md` "SagaInstance"; `.kiro/specs/saga-context-lifecycle/design.md`
  "Components and Interfaces", "Progress State Persistence Model"; noticed at 003 T029.
- **Status**: open (the user's call). 004 T103 appended Properties 21 to 28 to `saga-forge-framework/design.md`,
  each naming its test class, with a note that none of `saga-context-lifecycle/design.md`'s Properties 1 to 12 applies
  to the engine as written; that document and the stale `SagaInstance` section are unchanged. 016 appended rules R30 and
  R31, restated Properties 16 and 17 for any vocabulary and added Properties 48 and 49; jMolecules stays out of core
  (only `saga-forge-jmolecules` depends on it, Principle I).

## Governance

### G-GOV-01: "Zero-dependency core" is worded inconsistently
- **Description**: Constitution Principle I forbids runtime dependencies on Spring, a specific datastore or a
  specific transport; AGENTS.md's Module Map says core has "zero dependencies" outright, and 002/003 plans
  treated it as zero third-party runtime dependencies. Whether a stack-neutral library (e.g. annotation-only
  JSpecify) is allowed in core is therefore undecided.
- **Origin**: `.specify/memory/constitution.md` Principle I; `AGENTS.md` Module Map.
- **Decision (user, 2026-11-06)**: focused, stack-neutral dependencies are welcome and will be adopted when a
  feature needs them; each lands in the module that needs it, or in core only as annotation-only / test-scope.
  Acknowledged candidates: JSpecify (nullability), SLF4J (logging), ArchUnit (module-boundary tests, test
  scope), the JTA API (`jakarta.transaction-api`, transaction contract); later also Micrometer Observation,
  Failsafe/Resilience4j (behind framework-owned retry attributes, Principle II), an outbox library (Kafka
  feature) and a jMolecules adapter. Feature 004 (engine) stays dependency-free.
- **Status**: open until Principle I and the AGENTS.md Module Map are reworded to match (constitution
  amendment, at the first feature that adds one of these). The 004 plan adds a `saga-forge-runtime` module
  (`specs/004-saga-engine/research.md` §1), held by plan to Principle I's constraints (no Spring, datastore or
  transport types; no third-party dependency). The amendment should name it, since SLF4J and the JTA API would land
  there rather than in core.
- **Versions (010)**: `opentelemetry-api` 1.62.0 (brings `opentelemetry-context` and `opentelemetry-common`), from
  `opentelemetry-bom` 1.62.0 in the root `dependencyManagement`, matching Spring Boot 4.1.x; the Spring example's test
  scope uses `micrometer-tracing-bridge-otel` 1.7.2 (Boot 4.1.2's line) with its stale `slf4j-api` 1.7 excluded.
- **Update (010, 2026-11-12)**: the OpenTelemetry API (`io.opentelemetry:opentelemetry-api`, with
  `opentelemetry-context`) is the first third-party dependency of `saga-forge-runtime` and
  `saga-forge-transport-inmemory`; core stays dependency-free. The AGENTS.md Module Map is reworded with 010 (task
  T045).

## Step retry and command idempotency (005)

### G-005-01: No long or scheduled backoff
- **Description**: Retries wait in-process within the handling call, with the total backoff bounded by a
  framework-wide maximum (`specs/005-step-retry` FR-014, FR-014a). Waiting minutes or hours between attempts
  needs a durable scheduler, which does not exist; such policies are rejected at startup.
- **Origin**: `specs/005-step-retry/spec.md` FR-014a; user decision, 2026-11-09.
- **Status**: open (deferred; overlaps the "no waiting timeouts" deadline gap).

### G-ENG-25: No saga deadlines or waiting timeouts
- **Description**: a saga instance waits for its next event indefinitely. There is no way to declare that a step must
  follow within a time (a payment that never confirms, a partner that never answers), nor to trigger a timeout step or
  compensation when it does not. Applications must run a separate scheduled process that finds stale instances and
  publishes a timeout event.
- **Origin**: AGENTS.md "No waiting timeouts" (a deliberate scope decision since 002); recorded as its own gap at the
  first adoption (booking-service, 2026-11-12).
- **Remark**: a framework-owned declaration (for example a deadline attribute on `@SagaStep`, Constitution Principle II)
  plus a durable scheduler in the message store would cover it; relates to G-005-01 (no scheduled backoff), which
  needs the same scheduling mechanism.
- **Status**: closed 2026-11-25 by `specs/017-saga-deadlines` (`@StartDeadline`/`@DeadlineExpired`, message-store due
  times, `CommandGateway.schedule`/`cancel`). Remaining limits are G-017-01 to G-017-10. G-005-01/-02 (durable retry
  backoff) stay open: 017 left them to a later spec.

### G-ENG-26: A step runs at most once per saga instance
- **Description**: once a step completed, a further event of its type for the same instance is reported `DUPLICATE`
  and runs nothing (005). A saga therefore cannot react to a repeated business event (a second
  `DeliveryAttemptFailedEvent`, a further partial payment) or count occurrences; the integrating service has to own
  the repetition and report only the result.
- **Origin**: checkout example (`saga-forge-example` `example.checkout`, `docs/use-cases.md` §1), 2026-11-24.
- **Remark**: it is the duplicate check that makes redelivery safe, so lifting it needs a way to tell a redelivery from
  a new occurrence (the event's own id rather than its type).
- **Status**: open (accepted for now; revisit with an adopter that needs repeating steps).

### G-DOC-04: Two example stories
- **Description**: the README and `docs/use-cases.md` §1 tell the checkout story (`CheckoutSaga`, `FulfilmentSaga`),
  while `docs/guide/`, the test fixture's README, `saga-forge-example-spring` and the `saga-forge` agent skill still use
  `OrderProcessingSaga`.
- **Origin**: README and use-cases rewrite, 2026-11-24.
- **Status**: open (decide whether the checkout story replaces `OrderProcessingSaga` as the canonical example, and if so
  move the guide, the Spring example and the skill together).

### G-005-02: In-process retry blocks the caller and holds the instance
- **Description**: While a retry waits, the instance's unit-of-work lock is held and the caller (for Kafka, the
  consumer thread) is blocked, so other events for that instance wait and a long total backoff can trip
  transport-side timeouts.
- **Origin**: `specs/005-step-retry/spec.md` FR-014, Assumptions.
- **Status**: open (bounded by FR-014a; revisit with the Kafka transport).

### G-005-03: Outside systems are idempotent only if handlers pass the identity on
- **Description**: The framework guarantees a stable command identity and never re-handles a command whose
  handling committed, but a handler calling an outside system must pass the identity as that system's
  idempotency key; the framework cannot enforce it.
- **Origin**: `specs/005-step-retry/spec.md` FR-003, Assumptions.
- **Status**: open (documentation and example responsibility).

### G-005-04: Triggering commands are not deduplicated before a saga instance exists
- **Description**: 005 covers commands dispatched from saga steps and duplicate events for completed steps.
  Deduplicating the command or request that leads to a saga's start (two concurrent requests for the same
  booking) is not covered.
- **Origin**: `specs/005-step-retry/spec.md` FR-005, FR-021; `docs/architecture.md` "Idempotent step execution".
- **Status**: open (deferred).

### G-005-05: A crash during the first attempt is not counted
- **Description**: The attempt count is written only after a failed attempt claims the next one
  (`specs/005-step-retry` research §9). If the process stops during the first attempt of a fresh event, nothing
  is recorded, so a redelivery starts again at attempt 1; that one attempt is not counted against `maxAttempts`.
  Recording every first attempt would add a write to every unit of work.
- **Origin**: `specs/005-step-retry/research.md` §9; SC-005.
- **Status**: open (accepted trade-off).

### G-005-06: A retry of a start unit of work cannot resume after a crash
- **Description**: A retry claimed for the unit of work opened by a saga's start event (`pendingRetry.triggerStep` is
  the `@StartSaga` step) is resumed only within the same handling call. If the process stops while waiting, the
  redelivered start event finds the existing, still active instance and is reported `DUPLICATE_START`, so the claimed
  attempt never runs and the instance stays `CREATED`/`RUNNING` with its `pendingRetry` (like G-ENG-05). Retries of
  units of work opened by non-start events resume as designed.
- **Origin**: `specs/005-step-retry` research §9; found while writing `IdempotencyFaultInjectionTest` (T056).
- **Status**: open (decide with G-ENG-05 whether a redelivered start event may resume an active instance's claimed
  retry).

### G-005-07: No test for an event waiting on the instance during a retry
- **Description**: The attempt loop holds the in-process instance lock across attempts and waits, so a second event
  for the same instance waits until the loop ends (004 FR-025 holds). This follows from the structure (one lease per
  handling call) but no concurrency test asserts it; tasks.md T046 listed one.
- **Origin**: `specs/005-step-retry/tasks.md` T046.
- **Status**: open.

## Compensation (006)

### G-006-01: Retry exhaustion is a contract without a retry design
- **Description**: `specs/006-saga-compensation` FR-006a makes exhausted retries a final failure that starts
  compensation, but step retry is not designed; until it is, a step has one attempt and an unmarked failure ends
  `FAILED`. The retry design must reuse 005's failure classification (transient / final / final-by-exhaustion)
  and change `.kiro/specs/saga-forge-framework/` before adding attributes to `@SagaStep`.
- **Origin**: `specs/006-saga-compensation/spec.md` FR-006a, FR-006b; `docs/architecture.md` "Per-step retry
  policy with failure classification".
- **Status**: closed 2026-11-09 by `specs/005-step-retry`: retry with failure classification is implemented
  (`FailureClassification`, `SagaFailure.classification`/`attempts`), and 006 FR-006 to FR-006b reference it.

### G-006-02: A compensation does not wait for confirmation of the undo
- **Description**: A compensation is complete when its unit of work commits (FR-013). A refund refused by the
  provider after the command was accepted is not seen by the saga, which still ends "compensated".
- **Origin**: `specs/006-saga-compensation/spec.md` FR-013 (user decision, 2026-11-09).
- **Status**: open (deferred).

### G-006-03: No operator path out of "requires intervention"
- **Description**: A saga whose compensation failed ends "requires intervention"; resuming compensation or
  marking it resolved by hand is out of scope (FR-021).
- **Origin**: `specs/006-saga-compensation/spec.md` FR-016, FR-021.
- **Status**: closed by `specs/015-saga-operations` (2026-11-26): `SagaOperations.resumeCompensation` runs the failed compensations again in a new round, and `markResolved` records a by-hand fix. Was: open (deferred).

### G-006-04: No way to mark a step irreversible
- **Description**: A committed step without `@SagaCompensation` is treated as "nothing to compensate". A step
  whose effect cannot be undone cannot force "requires intervention".
- **Origin**: `specs/006-saga-compensation/spec.md` FR-007, Assumptions.
- **Status**: open (possible later extension).

### G-006-05: A compensating instance without a further event never resumes
- **Description**: Compensation runs in the handling call that triggered it. A crash midway leaves the instance
  `COMPENSATING`; the next event routed to it resumes the remaining compensations, but nothing resumes an instance
  that receives no further event (no sweeper; compare G-ENG-05).
- **Origin**: `specs/006-saga-compensation/research.md` §10, spec Assumptions.
- **Status**: closed by `specs/015-saga-operations` (2026-11-26): a recovery sweep resumes a `COMPENSATING` instance untouched for `stallAge`, and an operator can resume it at once. Was: open (deferred).

### G-006-06: A compensation sees the trigger's event type, not the event
- **Description**: `CompensationTrigger` carries the triggering event's class name, not the event, because events are
  not persisted and a resumed compensation must behave the same. Data a compensation needs from the event must be
  copied into `SagaContext` by the `@StartCompensation` step.
- **Origin**: `specs/006-saga-compensation/research.md` §4.
- **Status**: open (by design; revisit if authors need the event).

### G-006-07: Upgraded instances may get an approximate completion order
- **Description**: `schema-upgrade-006.sql` backfills `StepRecord.completionSequence` from `STEP_COMPLETED` history
  rows. Completed steps without a history row get sequences after those, ordered by step name, which may not be the
  true completion order.
- **Origin**: `specs/006-saga-compensation/research.md` §12.
- **Status**: open (accepted).

### G-006-08: Compensation blocks the caller and holds the instance
- **Description**: The whole compensation sequence runs on the thread that handled the triggering event and holds
  the in-process instance lock until it ends, like a waiting retry (G-005-02).
- **Origin**: `specs/006-saga-compensation/research.md` §7.
- **Status**: open (deferred).

### G-006-09: A failed compensation is never retried
- **Description**: A compensation that fails, even for a transient cause, ends the saga `REQUIRES_INTERVENTION` at
  once (FR-016); there is no retry policy for compensations.
- **Origin**: `specs/006-saga-compensation/spec.md` FR-016, FR-021; research §9.
- **Status**: open (deferred).

### Compensation (006), implementation notes
- **2026-11-09**: `specs/006-saga-compensation/tasks.md` implemented. Deviations from plan.md and data-model.md:
  - `SagaInstance` does not check that completed steps have distinct `completionSequence` values: the compatibility
    constructors default every completed step to 1, and existing callers (the Postgres decoder of 005 rows, test
    doubles) would break. The engine assigns distinct values; `ForwardTransition` keeps them unchanged.
  - A failed compensation with a transient cause is recorded `EXHAUSTED` after its single attempt (data-model.md
    said `FINAL` or `UNCLASSIFIED` only), so the cause stays visible; it is still never retried.
  - `SagaHandlingResult` allows handoff failures for `COMPENSATED` and `REQUIRES_INTERVENTION` too: the unit of work
    that started compensation committed and handed events off.
  - The canonical example's business failure is a stock shortage (`StockUnavailableEvent` recorded by `Order`), not
    a delivery rejection (FR-019 wording): the example's whole forward flow runs in one unit of work, so an outside
    rejection could never arrive after the payment committed. The engine fixture `DeliverySaga` covers the delivery
    rejection with a wait point.
  - R20's "missing @SagaStep" message reuses the R4 wording ("Method {m} in {c} is annotated with
    @StartCompensation but missing @SagaStep").
  - Postgres rejects a `COMPLETED` step without `sequence` (pre-006 JSON) with an `IllegalStateException` naming
    `schema-upgrade-006.sql`, instead of guessing an order.
  - SC-003 "zero duplicate compensations" holds for *committed* compensations: a compensation whose own unit of work a
    crash rolled back is invoked again on resume, with the same command identities (spec Assumptions: compensations
    must be idempotent at the business level). The fault-injection tests count `STEP_COMPENSATED` entries.
- **Changed test expectations** (behaviour change of FR-006): `RetryResumeTest.crashWhileWaiting` and
  `.interruptedWait` now expect `COMPENSATED` with a `RETRIES_EXHAUSTED` trigger instead of `FAILED EXHAUSTED` (the
  start step had committed). `FailureClassificationTest` is unchanged (its failing step runs in the start step's unit
  of work, so nothing committed). Message assertions in `RetryVocabularyTest`, column-count assertions in
  `LifecycleEntryRowsTest`, the step and attempt counts in the example tests, and `ForwardTransitionPropertyTest`'s
  model (new terminal statuses, trigger immutability) were updated. No existing `@SagaCompensation` fixture violated
  R21/R22.
- **Gap status**: G-006-01 closed by 005; G-006-02 to G-006-09 open as recorded above; G-003-23 closed (all Postgres
  container suites green).

## In-memory transport (007)

### G-007-01: Quarkus extension deferred; constitution amendment pending
- **Description**: Quarkus is to be an in-scope host framework next to Spring (user decision, 2026-11-11). 007 keeps
  the transport and log framework-free (FR-026) so a Quarkus extension needs no change to them, but delivers no
  Quarkus wiring. Quarkus has no equivalent of Spring Modulith's event publication registry, so it always uses Saga
  Forge's own log. Constitution Principle IV and Technical Constraints do not yet list Quarkus.
- **Origin**: `specs/007-in-memory-transport/spec.md` Clarifications, FR-029, Assumptions "Scope boundary".
- **Status**: open. Amend the constitution via `/speckit-constitution` before `/speckit-plan`; the extension is a
  later feature.

### G-007-02: Full starter autoconfiguration still deferred
- **Description**: 007 puts only this transport's Spring wiring (transaction manager, executor, lifecycle, Spring
  Modulith interop) into `saga-forge-spring-boot-starter`. Classpath detection of storage and transport and engine
  assembly remain a separate starter feature.
- **Origin**: `specs/007-in-memory-transport/spec.md` FR-029.
- **Status**: closed by 008 (2026-11-12): storage detection, runtime assembly and lifecycle live in
  `SagaRuntimeConfiguration`, `PostgresStorageConfiguration` and `SagaRuntimeLifecycle`; 007's acceptance suites run
  through the starter-assembled runtime (SC-006). Broker detection waits for the Kafka transport.

### G-007-03: Redelivery does not recover a stranded start
- **Description**: The durable log redelivers a start event after a crash, but the engine reports it as a duplicate
  start when the instance exists, so an instance whose first unit of work never committed stays stranded
  (G-ENG-05, G-005-06). 007 does not change that rule.
- **Origin**: `specs/007-in-memory-transport/spec.md` Edge Cases, Assumptions "Start-event recovery".
- **Status**: open (decide with G-ENG-05).

### G-007-04: Delivery order is per aggregate, not per saga instance
- **Description**: The transport cannot know which saga instance an event reaches before the engine routes it, so
  FR-007's order "per saga instance" is implemented per ordering key: the event's aggregate type and identifier (a
  command's aggregate identifier, or its sending saga). This equals the instance when `associationProperty` is the
  aggregate identifier. Positions are assigned at append, so two concurrent, unserialized units of work of one key can
  commit out of position order. Queries "by saga instance" (FR-022) find messages a saga produced; messages it received
  are found only by ordering key.
- **Origin**: `specs/007-in-memory-transport/research.md` §5, data-model.md.
- **Status**: open (accepted for 007).

### G-007-05: Spring Modulith completion lookup by event (risk R1)
- **Description**: Interop mode marks registry publications completed with `markCompleted(event, target)`, which finds
  the publication by the serialized event. The `SagaForgeEnvelope` must serialize deterministically; unverified.
- **Origin**: `specs/007-in-memory-transport/research.md` §10, Risks R1.
- **Status**: closed 2026-11-11. Interop uses `EventPublicationRepository` by publication id only
  (`create`, `markCompleted(UUID, Instant)`, `markFailed(UUID)`, `findIncompletePublications()`,
  `deleteCompletedPublicationsBefore`), checked with `javap` against Spring Modulith 2.1.1; the payload travels in
  `SagaForgeEnvelope` as JSON produced by Modulith's own `EventSerializer`. `ModulithInteropAcceptanceContainerTest`
  covers it end to end.

### G-007-06: Relay logic lives in the in-memory transport module
- **Description**: Claiming, ordering, backoff and set-aside are written in `saga-forge-transport-inmemory`. A Kafka
  outbox relay needs the same claim loop with a different sink; it may have to be extracted into a shared module.
- **Origin**: `specs/007-in-memory-transport/plan.md` Project Structure.
- **Status**: open (decide in the Kafka feature).

### G-007-07: Interop leasing reads every incomplete registry publication
- **Description**: `ModulithMessageStore.lease` resolves payloads by calling `findIncompletePublications()` and
  filtering by Saga Forge's target identifier, once per lease call. Fine for a modulith's volumes, but it reads every
  incomplete publication of the application (Saga Forge's and its listeners') each time; a backlog of many
  thousands would make leasing slow. Spring Modulith 2.1 has no lookup of several publications by id.
- **Origin**: `saga-forge-spring-boot-starter/.../modulith/ModulithMessageStore.java`; specs/007 research §10.
- **Status**: open (accepted for 007; revisit if Modulith adds an id lookup or a host reports slow leasing).

### G-007-08: Plain-Java detail tests are not run through the acceptance suite
- **Description**: tasks.md T072 asked to refactor the plain-Java tests of US1 to US4 to run through
  `TransportAcceptanceSuite`. They stay as detailed tests (fixture- and double-specific assertions); a separate
  `PlainJavaAcceptanceTest` runs the shared suite, so SC-008's three setups run the same four scenarios.
- **Origin**: specs/007 tasks.md T072.
- **Status**: accepted deviation.

### G-007-09: One running application instance per message store
- **Description**: the in-memory transport's relay assumes it is the only running consumer of its message store
  (`specs/007-in-memory-transport` FR-021). Leases keep two relays from delivering the same message at the same moment,
  but per-aggregate ordering, backoff and the poll loop are coordinated only within one process; a second instance
  against the same database is detected through heartbeats and logged (`saga.transport.secondInstance`), not
  prevented or coordinated. An application that runs several replicas (horizontal scaling, rolling deploys with
  overlap) is outside what the transport supports.
- **Origin**: `specs/007-in-memory-transport/spec.md` FR-021; recorded as its own gap at the first adoption
  (booking-service, 2026-11-12).
- **Remark**: options are a leader election (one active relay, others standby, using the heartbeat table), partitioned
  leasing by ordering key, or the Kafka transport for multi-instance deployments.
- **Status**: closed 2026-11-26 by `specs/013-active-standby-relay`: one relay leads under a fenced leader lease
  (`saga_message_store_leader`), the others stand by; heartbeats and `saga.transport.secondInstance` are removed. What
  remains is the throughput of one relay (G-013-02).

### In-memory transport (007), implementation notes
- 2026-11-11: implemented from `specs/007-in-memory-transport/tasks.md` (82 tasks).
- **Per module**: core — `Outbox` rename, `CommandDelivery`, `OutgoingCommand`, `OutgoingMessages.commands`,
  `Outbox.supportsCommands`/`committed`, `CommandReceiver`/`OutboxCommand`, `core.spi.store` (12 types), scanner R23.
  Engine — `OutboxCommitted` hook, outbox commands in the gateway and all three unit-of-work kinds,
  `SagaRuntime.commandReceiver()`, startup refusal for a OUTBOX handler with an outbox that cannot store commands.
  Transport — `InMemoryTransport`, `TransportSettings`, `MessageStoreQueries`, `Relay`, `KeyedWorkers`,
  `OrderingKeys`, `LogAppender`, `Backoff`. Postgres — `PostgresMessageStore`, `PayloadCodec` (typed JSON, separate
  from `JsonCodec`), schema plus `schema-upgrade-007.sql` with check constraints. Starter — `SpringTransactionBoundary`,
  `InMemoryTransportConfiguration`, `TransportProperties`, `TransportLifecycle`, `EventReceiverCustomizer`,
  `ApplicationEventBridge`, `ModulithInteropConfiguration`, `ModulithMessageStore`, `SagaForgeEnvelope`; versions pinned
  to Boot 4.1.2 / Framework 7.0.10 / Jackson 3.1.7 without importing Boot's BOM (G-DEP-01).
- **Tests** (full `-Pcontainer-tests` build, 2026-11-11): core 464, engine 675, transport 51, Postgres 212, starter 18,
  example 13 — all green, container suites included (run locally with Podman).
- **Deviations from the contracts**: `MessageStore.lease` returns `LeasedMessages` (readable and unreadable messages)
  instead of throwing `UnreadableMessageException`, so one bad payload does not abort a batch. R23 checks only the
  OUTBOX command types passed to `validateAll` (steps do not declare the commands they send); `send` also resolves the
  handler first. `TransportLifecycle` applies optional `EventReceiverCustomizer` beans (added so tests, and hosts for
  tracing, can wrap deliveries). Interop goes through `EventPublicationRepository` by id rather than the registry's
  lookup by event (G-007-05 closed). The R1 spike (T067) was replaced by a `javap` check of the 2.1.1 API plus
  `ModulithInteropAcceptanceContainerTest.oneOutbox`. Plain-Java detail tests stay as they are (G-007-08).
- **Naming** (2026-11-11, user decision): "claim" was replaced by "lease" throughout the message store, so the whole
  lifecycle reads lease / renew / release: `MessageStore.lease`, `LeasedMessages`, `leasedBy`/`leasedUntil`
  (`leased_by`/`leased_until`), `TransportSettings.leaseDuration`/`leaseBatchSize` (`saga-forge.transport.
  lease-duration`, `lease-batch-size`); the relay's loop is the "polling loop" (EIP Polling Consumer). Research §15.
- **Naming, part 2** (2026-11-11, PR review): `MessageLog` became `MessageStore` (`core.spi.store`, `StoredMessage`,
  `NewMessage`, `saga_message_store`), and `CommandDelivery.LOGGED` became `OUTBOX` (`OutboxCommand`, "outbox
  commands"). Research §16.
- **Gap status**: G-ENG-07 closed for hosts using the in-memory transport; G-007-01 to -04, -06 to -08 open or
  accepted as recorded above.

## Spring Boot starter (008)

### G-008-01: Spring Modulith event externalization and `Scenario` test support deferred
- **Description**: 008 gives Spring Modulith applications the single outbox (007), module-structure compatibility and
  delivery of saga-produced events to `@ApplicationModuleListener`s with Modulith's transactional semantics
  (FR-018a). Not covered: Spring Modulith's event externalization (publishing saga events to a broker through
  Modulith's externalization support) and `Scenario`-based test support for sagas in a Modulith application.
- **Origin**: `specs/008-spring-boot-starter/spec.md` Clarifications (Q1, option B chosen over C), FR-018b.
- **Remark for the next Spring Modulith spec**: start from FR-018a's in-transaction publication — externalization
  hooks onto the same registry entries. Decide how `Scenario` relates to the planned saga test fixture
  (`SagaFixture`) so the two do not grow into competing test APIs, and check overlap with the Kafka transport
  before externalizing to a broker.
- **Status**: open (deferred to a later Spring Modulith feature).

### G-008-02: Operator endpoint is read-only; write operations and richer views deferred
- **Description**: 008 exposes a read-only `sagaforge` Actuator endpoint (message counts per status, oldest unconsumed
  message age) and a health indicator that is down while messages are set aside. Not covered: redelivering set-aside
  messages through the endpoint, saga-instance views (status, steps, failure) and a way out of
  `REQUIRES_INTERVENTION` (G-006-03).
- **Origin**: `specs/008-spring-boot-starter/spec.md` Clarifications (Q2, option B chosen over C), FR-020.
- **Remark for the observability spec**: build on 008's endpoint and health indicator rather than adding a parallel
  surface; redelivery over HTTP needs a security decision (who may call it) and an audit trail; metrics (set-aside
  count, oldest unconsumed age, saga outcomes, retries) should mirror what the endpoint reports, and trace context
  should travel through the message store.
- **Update (010)**: metrics and trace context through the message store are covered by `specs/010-otel-observability`
  (the gauges read `MessageStoreQueries`, the endpoint's source). Write actions and saga-instance views stay open.
- **Status**: closed by `specs/015-saga-operations` (2026-11-26): the starter's `sagas` endpoint lists, shows and repairs instances (write access off by default, an authenticated principal required). Was: open (deferred to an operations feature).

### G-008-03: Events published through Spring's own publisher do not reach sagas
- **Description**: with 008, saga-produced events reach Spring listeners (FR-018a), but not the other way round: an
  event application code publishes through Spring's `ApplicationEventPublisher` is not routed to sagas. Sagas receive
  events through Saga Forge's `EventPublisher` or `DomainEvents.record`.
- **Origin**: `specs/008-spring-boot-starter/research.md` §8, contracts/application-events.md.
- **Status**: closed, 2026-11-26 (`specs/014-publish-once`). The starter's `InboundSagaEventListener` stores an event
  published through `ApplicationEventPublisher` (also Spring Data `@DomainEvents`) whose exact class some saga has a
  step for, in the publishing transaction, or records it in the unit of work running on the thread
  (`AlreadyPublishedEvents` keeps it from being published to Spring again); `PublishingGuard` keeps Saga Forge's own
  publications out; `saga-forge.application-events.inbound.enabled` (default `true`). `EventPublisher` also publishes to
  Spring (`ApplicationEventPublishingEventPublisher`). `after-delivery` is deprecated and refused with the route. Tests:
  `PublishOnceTest`, `InboundSagaEventListenerTest`, `PublishingGuardTest`, `AlreadyPublishedEventsTest`,
  `ApplicationEventPublishingEventPublisherTest`, `ApplicationEventsModeTest`; `PublishOnceContainerTest` (Postgres,
  rollback) written, not yet run (G-014-06).

### G-008-04: Repository tests cannot use `@SpringBootTest`
- **Description**: the repository stays on JUnit 5 (jqwik 1.9 runs on JUnit Platform 1.x), while Spring Framework 7's
  `SpringExtension` follows its JUnit line, so the starter's own tests use `ApplicationContextRunner` and
  `SpringApplicationBuilder` contexts. Applications using the starter are unaffected. Related to G-DEP-01.
- **Origin**: `specs/008-spring-boot-starter/research.md` §13.
- **Status**: open (decide together with G-DEP-01 and a jqwik upgrade).

### Spring Boot starter (008), implementation notes
- 2026-11-11 to 2026-11-12: implemented from `specs/008-spring-boot-starter/tasks.md` (T001 to T058).
- **Core**: `OutgoingMessages.recordedEvents` (sixth component; older constructors default it to `events`) and
  `Outbox.observesRecordedEvents()` (default `false`). **Deviation from research §8**: the runtime hands a batch that
  carries only recorded events to an outbox that opts in, so the default outbox keeps 004's "nothing to hand on,
  nothing stored" behaviour. Property 26 in `.kiro/specs/saga-forge-framework/design.md` says so.
- **Runtime**: `SagaUnitOfWork.buffered()` fills `recordedEvents`; tests `RecordedEventsTest`, Property 26 property
  test.
- **Starter**: as listed in AGENTS.md's Module Map. Deviations: no separate `SagaForgeStartupCheck` bean — storage
  detection (`StorageDetection`, keyed by module name so a second module can be simulated) and the Spring host checks
  run inside the `SagaRuntime` bean method, the two-runtime check in a shared `soleRuntime` used by the gateway,
  publisher and lifecycle beans; `SpringSagaObjectProvider.supports` also accepts saga classes without a bean that
  have a no-argument constructor, because the runtime asks the provider for every saga type (contract updated); the
  `in-transaction` mode decorates the `Outbox` bean through a `BeanPostProcessor`; the starter and the Spring example
  compile with `-parameters` (Spring Data maps constructor parameters by name).
- **007 changes**: `TransportLifecycle` no longer starts the runtime; the `SpringTransactionBoundary` and
  `PostgresMessageStore` beans moved to `SpringTransactionConfiguration` and `PostgresStorageConfiguration`;
  `saga-forge.transport.publish-application-events` was removed (replaced by `saga-forge.application-events.mode`);
  the acceptance app (`spring-test/acceptance/AcceptanceApp`) lets the starter assemble the runtime from a
  `SagaModelContributor`.
- **Found while implementing**: G-ENG-24 (an event its own instance runs is not handed to other saga types) and the
  first Postgres run of G-003-07 (`BigDecimal` in `SagaContext`).
- **Self-check (T056)**: FR-001 to FR-005 — `RuntimeAssemblyContainerTest`, `SagaModelCollectorTest`; FR-006 to FR-009
  — `MisconfigurationTest`, `StorageDetectionTest`, `InMemoryTransportConfigurationTest`; FR-010 to FR-013 —
  `SpringHostSpisContainerTest`; FR-014 — `OverridesTest`; FR-015 — `SagaForgePropertiesTest`, `ReadmePropertiesTest`;
  FR-016 — `SchemaInitializerContainerTest`; FR-017 — `MisconfigurationTest`, `FailureAnalyzersTest`; FR-018 — the 007
  Modulith interop acceptance suite; FR-018a — `ApplicationEventsModeTest`, `ModuleListenerContainerTest`; FR-018b —
  G-008-01; FR-019 — `ModulithModulesTest`; FR-020 — `ActuatorTest`. SC-001/SC-002 — `OrderApplicationContainerTest`
  (no assembly code); SC-003 — `MisconfigurationTest`, `SpringHostSpisContainerTest`; SC-004 — `OverridesTest`; SC-005 —
  `StartupOverheadTest` (18 ms for 20 sagas); SC-006 — `SpringOwnLogAcceptanceContainerTest`,
  `ModulithInteropAcceptanceContainerTest`.
- **Final checkpoint (T057, 2026-11-12)**: `mvn -B -Pcontainer-tests clean verify` green for the whole build, 1,502
  tests (core 465, runtime 678, in-memory transport 51, Postgres 212, starter 81, example 13, Spring example 2).

## Saga test fixture (009)

### G-009-01: Spring helper and test slice for the saga test fixture deferred
- **Description**: 009's fixture is framework-neutral: a test hands it saga and handler instances, which it may take
  from a Spring context itself. Not covered: a helper that builds the fixture from an application context's beans
  (sagas, handler hosts, `AggregateResolver`s, parameter resolvers), and a test slice annotation that starts a context
  without a database or transport.
- **Origin**: `specs/009-saga-test-fixture/spec.md` Clarifications (Q2, option A chosen over B and C), FR-013.
- **Remark**: build the helper on the starter's host SPIs (`SpringSagaObjectProvider`, `SpringHandlerInstanceProvider`,
  `SpringHandlerParameterResolver`, `SpringDataAggregateResolver`) rather than a parallel lookup; decide it together
  with Spring Modulith `Scenario` support (G-008-01) so the two do not compete.
- **Status**: closed by 020 (`specs/020-spring-context-tests`): `saga-forge-spring-boot-test` runs the starter's
  assembly with Saga Forge's storage and transport in memory (`@AutoConfigureSagaForgeTest`, `SagaForgeTestMode`) and
  exposes an attached `SagaFixture`; Modulith's `Scenario` stays a recipe for asynchronous listeners (G-020-08).

### G-009-02: The fixture's in-memory plug-ins duplicate the runtime's test doubles
- **Description**: `saga-forge-test` ships its own in-memory transaction boundary, storage provider and context store as
  main code; the runtime keeps `InMemoryTransactionBoundary`, `TransactionalInMemoryStorageProvider` and
  `ConcurrentSagaContextStore` in its test-jar. Maven forbids the runtime's tests depending on the fixture (cycle), so
  the two copies can drift.
- **Origin**: `specs/009-saga-test-fixture/research.md` §6.
- **Status**: open (accepted; revisit with a shared testkit module if a Quarkus host needs the same plug-ins).

### G-009-03: The durable `SagaContext` value rule is duplicated from Postgres
- **Description**: the fixture checks `SagaContext` values against the types every supported durable store persists,
  today Postgres's `JsonCodec` rule, re-implemented in the fixture because it must not depend on a storage module.
- **Origin**: `specs/009-saga-test-fixture/research.md` §8, contracts/context-value-rule.md.
- **Status**: open (guarded by `DurableContextValueContractTest` in `saga-forge-storage-postgres`; each new storage
  module must add the same test and narrow the rule if it accepts less).

### G-009-04: Record-and-answer still needs a handler class for outbox commands
- **Description**: the runtime refuses to store a `@Command(delivery = OUTBOX)` command whose type has no handler route
  (`NoCommandHandlerException` at `send`, rule R23 at validation). The command interceptor sees outbox commands only
  when they are delivered, so in record-and-answer mode a saga that sends one fails unless the test registers the
  handler's class with `register(...)` (the handler is then still not run unless passed to `handlers(...)`).
- **Origin**: `specs/009-saga-test-fixture` implementation (`EngineCommandGateway.sendWithin`), contracts/command-interceptor.md
  obligation 1.
- **Status**: open (documented in the fixture README; relax only together with R23).

### G-009-05: The fixture's aggregate store copies only aggregates with a no-argument constructor
- **Description**: the in-memory aggregate store hands handlers a field-by-field copy so a rolled-back unit of work
  leaves the stored aggregate untouched. A class without a no-argument constructor (the canonical `Order`, Spring
  Data aggregates with a `@PersistenceCreator`) cannot be copied generically and is shared, so a change a handler made
  in a rolled-back unit of work stays visible in `fixture.aggregate(...)`.
- **Origin**: `specs/009-saga-test-fixture` implementation (`AggregateStore`, `Model.shallowCopy`), research §7.
- **Status**: open (documented; a copy hook on the builder could close it).

### G-009-06: The fixture does not emulate Postgres's number read-back
- **Description**: Postgres reads an integral `SagaContext` value inside the `int` range back as `Integer`
  (G-003-07), so `getState(key, Long.class)` on a small `Long` fails there; the fixture's context store keeps the
  `Long`, so a fixture test does not catch it. The value check (FR-019) only rejects types storage cannot persist.
- **Origin**: `specs/009-saga-test-fixture` implementation, `DurableContextValueContractTest` (which normalizes
  numbers for that reason).
- **Status**: open (decide with G-003-07: emulate in the fixture, or make storage keep the declared type).

### G-009-07: Outbox commands are reported at delivery, not at send
- **Description**: the fixture records an outbox command when the runtime delivers it through `CommandReceiver`, so in
  `result().commands()` it follows the commands handled inside the sending unit of work, whatever the order the step
  sent them in. Its `CommandId` still names the sending step.
- **Origin**: `specs/009-saga-test-fixture` implementation (`FixtureCommandInterceptor`, `LoopBackTransport`).
- **Status**: open (accepted).

## Observability (010)

### G-010-01: Trace context propagation for the Kafka transport not yet built
- **Description**: 010 stores trace context with each message of the in-memory transport's message store and restores
  it on delivery. The Kafka transport does not exist yet; when built, it must carry the same carrier (Kafka headers)
  and open the same `DELIVERY` observation.
- **Origin**: `specs/010-otel-observability/spec.md` Assumptions, contracts/message-context.md.
- **Status**: open (deferred to the Kafka transport).

### G-010-02: Telemetry overhead measured only on the in-memory runtime
- **Description**: SC-004's budget (at most 5% longer units of work) was measured with `TelemetryOverheadTest`
  (`-Dsaga.performance=true`): 10,000 three-step sagas over the in-memory runtime took 5,072 ms with
  `OpenTelemetry.noop()` and 5,052 ms with an SDK on a discarding exporter (ratio 0.996, one run, within noise). No
  separate measurement over Postgres was taken; with database round trips the relative cost can only be lower.
- **Origin**: `specs/010-otel-observability/research.md` §11, risk R1; tasks.md T042.
- **Status**: open (accepted: measured within budget in memory; repeat on Postgres if a regression is suspected).

### G-010-03: Spring Modulith listeners' trace continuity depends on Modulith
- **Description**: saga events published to Spring inside the unit of work reach `@ApplicationModuleListener`s after
  the commit on Modulith's threads; whether those listeners continue the saga's trace is Spring Modulith's own
  observability support, not Saga Forge's.
- **Origin**: `specs/010-otel-observability/research.md` risk R3.
- **Status**: open (documented; revisit with G-008-01).

### G-010-04: Diagnostics carry trace ids as keys, not through MDC
- **Description**: the runtime logs through `System.Logger`, which has no MDC; 010 appends `traceId=`/`spanId=` keys to
  its diagnostic lines, and relies on the log backend's own OpenTelemetry or Micrometer Tracing integration for MDC
  fields. A switch to SLF4J (G-GOV-01 candidate) would allow MDC directly.
- **Origin**: `specs/010-otel-observability/research.md` §6.
- **Status**: open (accepted); partly addressed by 019: with `saga-forge.metadata.mdc-keys` the starter puts the
  saga's process metadata in the MDC around every unit of work and relay delivery, so log lines written there carry
  it. The runtime's own diagnostics still go through `System.Logger` and carry trace ids as keys.

### G-010-05: Saga metrics through the OpenTelemetry API may miss Micrometer-only Spring setups
- **Description**: 010 records metrics with OpenTelemetry's `Meter`. A Spring Boot application that exports metrics
  only through a Micrometer `MeterRegistry` (and uses OpenTelemetry for traces only, through Micrometer Tracing's
  bridge) does not see them unless its OpenTelemetry SDK has a metric exporter.
- **Origin**: `specs/010-otel-observability/research.md` §4, risk R2 (revised Q1: direct OpenTelemetry API).
- **Finding (T001, 2026-11-12)**: Spring Boot 4.1's `OpenTelemetrySdkAutoConfiguration` builds the `OpenTelemetrySdk`
  bean from optional `SdkTracerProvider`, `ContextPropagators`, `SdkLoggerProvider` and `SdkMeterProvider` beans, and
  Spring Boot configures no `SdkMeterProvider` itself (its own metrics go through Micrometer, e.g.
  `micrometer-registry-otlp`). So saga spans are exported out of the box, saga metrics only when the application
  defines an `SdkMeterProvider` with an exporter; the starter README shows one.
- **Status**: open (documented).

### G-010-06: No Micrometer instrumentation
- **Description**: Q1 was first answered with an own observation SPI plus OpenTelemetry and Micrometer adapters, then
  revised to direct OpenTelemetry API instrumentation (2026-11-12, user decision). Micrometer users get saga spans
  through Micrometer Tracing's OpenTelemetry bridge. If native Micrometer support is added later, it should depend on
  `micrometer-observation` only (the instrumentation API libraries such as Spring Framework use; `micrometer-core` is
  needed only to register meters directly), live in its own optional module, and never run beside the OpenTelemetry
  instrumentation for the same runtime, or bridged applications would record every span twice.
- **Origin**: `specs/010-otel-observability/spec.md` Clarifications (Q1 revised).
- **Status**: open (deferred until a user needs Micrometer-native metrics).

## Adoption backlog (booking-service, 2026-11-12; revised 2026-11-19)

The first production adopter is booking-service: a Spring Boot monolith with one Java module per bounded context,
integrated through events, no message broker, using the starter, Postgres storage and the in-memory transport
(DEC-REL-01). Its first migration attempt (2026-11-19) reordered the backlog. The feature order, the briefs and what
was kept out of the library are in `.specify/memory/roadmap.md`:

1. ~~011 outcome events, the `COMPENSATION_FAILED` rename, one unit of work (G-ADOPT-01, G-011-02)~~ done
   2026-11-20
2. 012 outbox command failure feedback (G-ADOPT-02) - done 2026-11-24
3. 013 active/standby relay (G-007-09) - done 2026-11-26
4. 014 publish once: Spring events reach sagas, saga events reach Spring (G-008-03, G-ENG-24) - done 2026-11-26
   (`specs/014-publish-once`; container suites pending, G-014-06); two logs (Saga Forge's own, Modulith's registry)
5. 015 saga operations (G-006-03, G-008-02, G-006-05, G-ENG-05) - done 2026-11-26 (`specs/015-saga-operations`), without retry
   5b. 015b retry a failed saga from its failed step (G-015-01), split from 015; after 014 and 016 (2026-11-26)
6. 016 marker SPI and jMolecules adapter (G-ADOPT-04) - done 2026-11-27 (`specs/016-marker-spi-jmolecules`)
7. 017 saga deadlines and scheduled commands (G-ENG-25) - done 2026-11-25; durable backoff (G-005-01, G-005-02)
   left to a later spec
8. 018 versioned schema migrations (G-003-25) - done 2026-11-27 (`specs/018-versioned-schema-migrations`)
9. 019 process metadata (G-ADOPT-05) - done 2026-11-27 (`specs/019-process-metadata`)
10. 020 Spring context tests without a database (G-009-01; needs a scope decision, Principle IV)
11. 021 sender-supplied command identity: idempotency keys for `send` and keyed `schedule` (G-ADOPT-06, G-ADOPT-09) -
    done 2026-12-05 (`specs/021-sender-command-identity`)
12. 022 failure policy for outbox commands: classification by exception type, per-command retry budget, failure
    reports (cause types, non-saga commands), Resilience4j interplay (G-ADOPT-08, G-ADOPT-10 to G-ADOPT-13) - done
    2026-12-05 (`specs/022-outbox-failure-policy`)
13. 015b retry a failed saga from its failed step (G-015-01), moved after 022: booking-service does not need it

Added 2026-12-02 from booking-service's 060 migration (G-ADOPT-14 to G-ADOPT-17): patch 0.6.1 for the model collector
(G-ADOPT-14) and the health default (G-ADOPT-15), ahead of 021; 023 message operations (G-ADOPT-16) after 022 and before
015b; outbox handlers' transaction documented now and probed in 022 (G-ADOPT-17), no new API.

Added 2026-12-05 from booking-service's 0.7.0-SNAPSHOT migration (SF-25 to SF-27): G-ADOPT-19 (keyed schedule after
cancel) before the 0.7.0 tag; G-ADOPT-18 (`SagaFailed` causes) in 0.7.0 or 0.7.1; G-ADOPT-20 (key parts on
`CommandFailed`) in 0.8.0, moved to 0.9.0 (not in the 0.8.0 tag). Their Q3 confirms type lists suffice for classifiers (022 needs no predicate rule).

Added 2026-12-08 from booking-service SF-28: G-ADOPT-21 (stable message names), done as 024 for 0.9.0 (0.8.0 was already tagged at 023's merge).

Order revised 2026-11-27 (user) after booking-service's 0.5.0 assessment: 021 and 022 remove the workarounds that are
awkward in client code; 015b follows. The assessment recommends migrating on 0.5.0 now.

Order revised 2026-11-26 (user): 014, then 016, then 015b. booking-service needs deadlines, so it runs Saga Forge's
own log beside Modulith's registry (`modulith-interop=false`).

Also open from the 2026-11-12 list: G-010-05 (saga metrics need an OpenTelemetry metric exporter in Spring Boot).
Revisit the order with feedback from booking-service before each release.

Correction (2026-11-27, user): booking-service never adopted Saga Forge. Its feedback came from a migration
attempt, not from running Saga Forge, so it has no copied schema or schema drift test; roadmap 018's W11 and the 018
spec's SC-006 rested on that mistake and are withdrawn. Treat the other Wn items as reported needs, not workarounds
in production.

### G-015-01: An operator cannot retry a failed saga from its failed step
- **Description**: 015's operations API resumes compensation, compensates and marks resolved, but cannot re-run the step
  of a `FAILED` instance after its cause was fixed: the runtime does not keep the triggering event. Operators can only
  compensate such an instance or mark it resolved.
- **Origin**: `specs/015-saga-operations/spec.md` D1, FR-040; user decision, 2026-11-26.
- **Status**: open (roadmap item 015b, next after 015).

### G-015-02: The recovery sweeper runs on every application instance
- **Description**: every instance sweeps on its own schedule; safety comes from the instance lock and the admission
  re-read, not from the relay's leadership. Sweeping only on the leader would save queries, but ties recovery to a
  transport; that optimisation was not taken.
- **Origin**: `specs/015-saga-operations/research.md` R7.
- **Status**: accepted.

### G-015-03: A resume keeps only the latest round's compensation failure on the instance
- **Description**: `resumeCompensation` resets failed compensations to `NOT_ATTEMPTED`, so `StepCompensation` shows the
  latest round only; earlier failures live in the lifecycle history.
- **Origin**: `specs/015-saga-operations/research.md` R4.
- **Status**: accepted.

### G-015-04: Repairs and sweeps run compensations in the calling thread
- **Description**: like G-006-08, a repair holds the instance and runs every compensation before it returns; a long
  compensation blocks the HTTP call of the `sagas` endpoint and a sweep's thread.
- **Origin**: `specs/015-saga-operations/research.md`.
- **Status**: open.

### G-015-05: No bulk repair over a query
- **Description**: every repair acts on one instance; an operator repairs many by listing and repairing each.
- **Origin**: `specs/015-saga-operations/spec.md` Out of scope.
- **Status**: open.

### G-015-06: Listings are not snapshot-consistent across pages
- **Description**: each page is its own read over a keyset cursor (`lastModifiedAt`, `sagaId`); an instance modified
  between two pages may appear on both or neither.
- **Origin**: `specs/015-saga-operations/research.md` R2.
- **Status**: accepted.

### G-015-07: The abandoned-start report is deduplicated in process memory only
- **Description**: `AbandonedStartPolicy.REPORT` logs `saga.recovery.startAbandoned` once per instance per process
  (`AbandonedStartReports`); after a restart, or on each application instance, it is logged again.
- **Origin**: `specs/015-saga-operations/research.md` R9.
- **Status**: accepted.

### G-015-08: A stopped runtime cannot be started again
- **Description**: `SagaRuntime.stop()` (called by the starter's `SagaRuntimeLifecycle.stop()`) ended the recovery
  sweeps and the instance gauge and left the runtime `STOPPED`; `start()` then threw. The in-memory transport's relay
  had the same one-shot lifecycle since 007 (`Relay.start()` required `CREATED`), so a Spring context that stopped and
  started its lifecycle beans again (`context.stop(); context.start()`) failed on the restart.
- **Origin**: `specs/015-saga-operations` implementation, 2026-11-26.
- **Status**: closed, 2026-11-26. `SagaRuntime.start()` on a runtime stopped after a successful start resumes the
  background work (sweeps, gauge) and accepts work again, without validating or registering the model a second time;
  a runtime stopped before it ever started still refuses a start. `Relay.start()` accepts `STOPPED` (it leases afresh
  what the stop released) unless the previous coordinator thread is still alive, and `LeaderElector.start()` clears
  its stopped flag so it acquires again after `resign()`. Tests: `SagaRecoveryTest.restartAfterStop`,
  `ShutdownTest.restartAfterStop`, `SagaRuntimeLifecycleTest.startAfterStop`,
  `RuntimeAssemblyContainerTest.contextStopAndStart` (Postgres). A delivery still running when its stop timed out keeps
  running after a restart, and its released message may be delivered again (at least once, as before).

### G-015-09: Test coverage left out of 015's implementation
- **Description**: contract cases with no automated test: ST2 (two redeliveries racing to adopt one stranded start,
  guarded by the re-read under the instance lock), CP3 (an open deadline closed by an operator's `compensate`, which
  goes through the same `EngineSagaLifecycle.replace` as 017), SW10 (a sweep error isolated per instance), the instance gauge's recount cache, and ST4 on Postgres (forcing a crash
  between the creation write and the first unit of work needs a fault the database cannot inject). The fixture has no
  crash injection, so stalls and abandoned starts are not reachable through `SagaFixture`. Postgres scale cases are
  reduced (`OperationsAcceptanceTest`: 40 stalled instances, 60 listed).
- **Origin**: `specs/015-saga-operations/tasks.md` "Implementation notes".
- **Status**: open.

## Release and distribution

### DEC-REL-01: Published to Maven Central under Apache-2.0
- **Decision (user, 2026-11-12)**: Saga Forge is published to Maven Central through the Sonatype Central Portal, under
  the namespace `io.github.gkosharovdev` (verified through GitHub sign-in), licensed Apache-2.0 (`LICENSE`). First
  consumer: the booking-service monolith (one module per bounded context, events between them, no broker), using the
  starter, Postgres storage and the in-memory transport.
- **How**: root POM metadata (url, licenses, developers, scm, issue management) and a `release` profile (sources,
  Javadoc with `doclint all,-missing`, GPG signing with loopback pinentry, `central-publishing-maven-plugin` 0.8.0
  excluding the examples and placeholder modules); `.github/workflows/release.yml` publishes on a `vX.Y.Z` tag after
  the full build with container suites, version taken from the tag (`versions:set`), master stays `-SNAPSHOT`. The
  workflow never pushes to master: after the publish its `bump` job opens a pull request (`Start X.(Y+1).0-SNAPSHOT
  after vX.Y.Z`, branch `chore/next-snapshot-X.(Y+1).0`, `GITHUB_TOKEN` with only `contents: write`,
  `pull-requests: write` and `actions: write`, the last to start CI on the branch with `gh workflow run ci.yml`,
  since its pushes start no workflow) that sets the POMs to `X.(Y+1).0-SNAPSHOT` and the Saga Forge version in the
  docs to `X.Y.Z` (`.github/scripts/set-docs-version.sh`, then `build-llms-full.sh`). The docs always name the latest published
  version, not master's snapshot. The maintainer reviews the proposed next version before merging: minor by default,
  edited on the branch for a patch line. Qualified tags (`-RC1`) get no bump. History: master was found still on
  `0.1.0-SNAPSHOT` after 0.3.0 had shipped and was set to `0.4.0-SNAPSHOT` in PR #23 (2026-11-26); the bump was
  automated and the docs set back to 0.3.0 the same day.
  Deployments wait for a manual "Publish" unless the repository variable `CENTRAL_AUTO_PUBLISH` is `true`.
- **Versioning**: semver; before 1.0 a minor release may break the API, a patch release never does; `internal`
  packages carry no compatibility promise. Release notes list schema upgrade scripts and new schema versions, and
  whether a new version keeps the previous release working during a rolling deploy (G-018-04).
- **Release step (018)**: add the SHA-256 of each newly released `migration/V*.sql` to
  `saga-forge-storage-postgres/src/test/resources/.../released-migrations.sha256`, so `ReleasedMigrationsTest` freezes it
  (V5 at the release that ships 018).
- **Javadoc**: making the release build pass fixed type-level `<h3>` headings (now `<h2>`), `@throws` tags on record
  comments (moved into a sentence about the canonical constructor) and one block-tag-looking continuation line.

### G-REL-01: Test jars are published
- **Description**: core, runtime and the in-memory transport attach `tests` jars (in-memory doubles, contract suites,
  the 002 harness), and the release publishes them. They are useful to storage and transport implementers but have no
  compatibility promise and expose test-only types.
- **Origin**: release setup (DEC-REL-01).
- **Status**: open (accepted for 0.x; decide before 1.0 whether to keep, rename to a `*-testkit` module, or stop).

### G-REL-02: "Internal" types are public classes
- **Description**: several types public only for wiring are visible to users: `runtime.internal.EngineSettings`,
  `Diagnostics`, `RetrySettings`, `TimeAndIdentity`, `transport.inmemory.internal.TransportInstrumentation`, and the
  test jars. Only documentation (README "Releasing") says they carry no compatibility promise; no JPMS module
  descriptor or ArchUnit rule enforces it.
- **Origin**: release setup (DEC-REL-01).
- **Status**: open (revisit with JPMS `module-info` or an ArchUnit boundary test before 1.0).

### G-REL-03: Snapshots are not published
- **Description**: only tagged releases reach Maven Central; `-SNAPSHOT` builds are not published anywhere, so a
  consumer can try unreleased changes only by building locally (`mvn install`).
- **Origin**: release setup (DEC-REL-01).
- **Status**: open (the Central Portal supports snapshot publishing if it is needed).

## Repository hygiene

### G-REPO-01: Eclipse files untracked and not ignored
- **Description**: Eclipse files show up untracked in `git status --short`: `.project` and `.settings/` at the
  root, and `.project`, `.classpath` and `.settings/` in every module. `.gitignore` does not list them.
- **Origin**: `.gitignore`.
- **Status**: open.

### G-REPO-02: IDE compiler output in Maven `target/` breaks incremental `mvn test`
- **Description**: The Eclipse `.classpath` files point the IDE's compiler (ECJ) at Maven's `target/classes`
  and `target/test-classes`. ECJ rejects `ValidationReportTest.java:151` (a generic `containsExactly` call
  javac accepts) and writes "Unresolved compilation problem" class files that are newer than the sources, so
  Maven skips recompiling and `mvn -pl saga-forge-storage-postgres -am test` failed with 3 errors in
  `ValidationReportTest$ValidateAll` until `mvn clean` was run.
- **Origin**: `saga-forge-*/.classpath`; `saga-forge-core/src/test/.../scanner/ValidationReportTest.java`.
- **Status**: open.

## Consumer documentation

### G-DOC-01: README pitch example and `@ReadModel` are not backed by compiling code
- **Description**: the consumer guide (`docs/guide/`) copies every snippet from compiling code, but the README's
  `CreateBookingSaga` pitch example (with `Inventory`, `PaymentService`) exists only in the README, and
  `docs/architecture.md#vocabulary` mentions a `@ReadModel` marker that `saga-forge-core` does not define.
- **Origin**: consumer guide work (`docs/guide/`, 2026-11-13).
- **Status**: partly closed (2026-11-24): the README example is now `CheckoutSaga`, copied from compiling code in
  `saga-forge-example` (`example.checkout`) and covered by fixture tests. `CreateBookingSaga` remains only as a
  test fixture in `saga-forge-core`; `docs/use-cases.md` no longer shows it. `@ReadModel` is still open (drop or
  implement).

### G-DOC-02: The guide is checked by hand against the code
- **Description**: `docs/guide/` snippets were verified line by line against the sources when written, and CI only
  checks that `llms-full.txt` matches the guide (`docs/guide/build-llms-full.sh`). Nothing fails the build when a
  snippet's source changes, or when a scanner or startup error text in `validation-rules.md` drifts from
  `ReflectiveAnnotationScanner`/`StartupChecks`.
- **Origin**: consumer guide work (`docs/guide/`, 2026-11-13).
- **Status**: open (a test like the starter's `ReadmePropertiesTest` could check the error texts and snippet lines).

### G-DOC-03: Unit-of-work and failure behaviour that adopters miss
- **Description**: five points are documented only in Javadoc or not at all, and the first adopter planned around
  them wrongly: (1) a `FINAL` failure compensates only after a unit of work of the instance committed; in the start
  step, or anywhere in an in-process chain, it ends `FAILED` (the `saga-forge` skill implies otherwise); (2) events that
  continue the same instance run in the same unit of work (`SagaUnitOfWork`), which sets transaction size, lock time
  and whether compensation can happen; (3) `CommandGateway.send` marks the transaction rollback-only before rethrowing
  (`EngineCommandGateway`), so a step cannot catch a rejection to branch on it; (4) which route reaches which Spring
  listener, and how durably (`ApplicationEventBridge` vs `ApplicationEventPublishingOutbox`); (5) an outbox command's
  handler failure is not reported to the sending saga (G-ADOPT-02).
- **Origin**: booking-service feedback D1 to D5 (2026-11-19), `.specify/memory/roadmap.md`.
- **Status**: open (doc fix in `docs/guide/`, `docs/agents/saga-forge/SKILL.md`, `docs/agents/AGENTS-snippet.md`).
  Point (1) is in the skill and the AGENTS snippet since 011; point (4) for outcome events in `docs/guide/operations.md`
  "Outcome events"; the rest is open. Re-raised by the 0.5.0 assessment (SF-18, 2026-11-27): D2 and D3 are still not
  stated as rules in the guide.

### G-DOC-05: Documentation points from the booking-service 0.5.0 assessment
- **Description**: (1) SF-17: the guide does not say what the inbound route does with an event published through
  Spring's `ApplicationEventPublisher` inside a unit of work. `InboundSagaEventListener`'s Javadoc says that inside a
  saga unit of work it is recorded there, like `DomainEvents.record` (no extra poll); whether an outbox command
  handler's own unit of work counts as "inside" must be confirmed before the guide states it (latency of every
  outbox hop depends on it). (2) SF-18: `SagaStatus.COMPENSATION_FAILED`'s Javadoc says "Named COMPENSATION_FAILED
  before 0.2.0"; it should say `REQUIRES_INTERVENTION`. (3) The guide says events are harvested "after each aggregate
  command handler"; it should add, as `AggregateEventSource`'s Javadoc does, that service handlers are not harvested.
  (4) The "Limitations (0.4.0)" heading: fixed by the release workflow's PR #31.
- **Origin**: booking-service 0.5.0 assessment SF-17, SF-18 (2026-11-27).
- **Status**: open (doc fix, no spec; take with G-DOC-03).

## Adopter feedback (booking-service, 2026-11-19)

Gaps found by the first migration attempt. Feature briefs and the verdict on each proposal are in
`.specify/memory/roadmap.md`.

### G-ADOPT-01: A terminal saga emits nothing applications can react to
- **Description**: completing, failing or compensating writes the instance and
  history only. A `FINAL` failure before any commit writes `FAILED` silently (`AttemptLoop`, `FailedWrite`).
  Applications poll storage to learn outcomes.
- **Origin**: booking-service feedback SF-1 (W1, W2).
- **Status**: closed by `specs/011-saga-outcome-events` (2026-11-20): every terminal transition records one outcome
  event (`SagaCompleted`, `SagaFailed`, `SagaCompensated`) in the unit of work that writes the status, including the
  `FAILED` write of a failure before any commit.

### G-ADOPT-02: An outbox command's failure is not reported to the sending saga
- **Description**: a handler failure of a `@Command(delivery = OUTBOX)` command goes to the relay's retry and
  set-aside path (`Relay`: retried up to `maxAttempts`, `FinalFailure` not recognised, then set aside). The sending
  instance never learns it, so a saga cannot both commit a step on its own and compensate when the step's follow-up
  fails; with in-process chaining a multi-step saga is one unit of work and compensation is unreachable.
- **Origin**: booking-service feedback SF-2 (W3, W4).
- **Status**: closed by `specs/012-outbox-command-failure-feedback` (2026-11-24): the relay classifies a failed
  outbox command, reports a saga-scoped one it gives up on through `CommandReceiver.receiveFailure`, and the runtime
  compensates the sending instance (trigger kind `COMMAND_FAILED`) with the set-aside in the same transaction. A
  step-level commit boundary (SF-2a) stays deferred.

### G-ADOPT-03: Persisted failure messages are not redacted
- **Description**: `SagaFailure.message` and lifecycle history store raw exception messages, which can contain
  credentials. Telemetry content recording is off by default, but storage has no equivalent.
- **Origin**: booking-service feedback SF-8 (W13).
- **Status**: open. Dropped from feature 011 (user, 2026-11-20): logs and spans can be cleaned with existing tools
  (Logback `%replace`, Log4j2 `RegexReplacement`, the OpenTelemetry Collector's `redaction`/`transform` processors);
  what Saga Forge stores in its own tables is still undecided.

### G-ADOPT-04: Only Saga Forge's own markers are recognised; events cannot be harvested from aggregates
- **Description**: `@DomainEvent(aggregate = X.class)` requires `X` to carry `@Aggregate`, and recording needs the
  static `DomainEvents.record`. A domain that depends only on jMolecules must double-annotate or translate events in
  the application layer. architecture.md "jMolecules consideration" states the intent, nothing is built.
- **Origin**: booking-service feedback SF-3 (W5, W6).
- **Status**: closed, 2026-11-27 (`specs/016-marker-spi-jmolecules`): `core.spi.model.DomainTypes`/`DomainTypeResolver`,
  the `saga-forge-jmolecules` module and the `AggregateEventSource` SPI. No starter Spring Data source: 014's inbound
  route already delivers `@DomainEvents`. Limits G-016-01 to G-016-09.

### G-ADOPT-05: No process metadata on instances or messages
- **Description**: an instance records no correlation data, and steps and handlers do not see the triggering
  request's context. Only OpenTelemetry trace context travels on messages (010).
- **Origin**: booking-service feedback SF-10 (W15); relates to G-010-04.
- **Status**: closed 2026-11-27 by `specs/019-process-metadata`: `SagaMetadata` on instances, history entries and
  messages, the `MetadataAccessor` SPI, a `SagaMetadata` saga field and handler parameter, and the starter's MDC
  accessor (`saga-forge.metadata.mdc-keys`). No fixed "initiator" field.

### G-ADOPT-06: `CommandId` is random outside a saga step
- **Description**: `CommandId.unscoped` is random, so a command sent while handling a delivered message outside a
  saga (a policy) gets no stable identity, though one could be derived from the message id.
  Checked against 0.5.0 (2026-11-27): `send` outside a saga takes `CommandId.unscoped` (`BoundUnitOfWork.nextCommandId`)
  and `schedule` a message id built from the random unit-of-work id (`UnitOfWork.nextScheduledMessageId`), so a policy
  that is redelivered (an `@ApplicationModuleListener`, at least once) appends a second message the store cannot
  recognise. The relay itself is safe: an outbox command is marked consumed inside its handler's transaction. The
  message id cannot be derived from a Modulith delivery either, since Saga Forge never sees Modulith's publication id,
  so the identity has to come from the sender. The adopter's interim convention (every scheduled command carries its
  `dueAt`, the aggregate ignores a stale one) does not stop two commands scheduled for the same due time (a reminder
  sent twice), and handlers keep two idempotency paths (`commandId.value()` from sagas, a business key from policies).
- **Origin**: booking-service feedback SF-9 (W14); 0.5.0 assessment SF-15 (2026-11-27), see G-ADOPT-09.
- **Status**: closed by `specs/021-sender-command-identity` (2026-12-05): `CommandGateway.send(command, IdempotencyKey)`
  gives a key-derived `CommandId` and stores an outbox command once while retained (Property 51).

### G-ADOPT-07: An instance has exactly one association
- **Description**: the association is set at start and cannot be extended, so every event a saga reacts to must carry
  that value. The `saga_association` table already allows several rows per instance.
- **Origin**: booking-service feedback SF-13. Raised from P3 to P2 on 2026-12-14 (booking-service PR 89, the moved
  `ReopenLapsedBookingSaga`): the saga is associated by `bookingId` only, so a late refusal event for an earlier reopen
  request could match a newer instance of the same booking and compensate it; booking relies on publication order.
  Associating the instance with `changeRequestId` in its start step closes it and also answers G-ADOPT-22.
- **Status**: closed by `specs/025-additional-associations` (target 0.10.0): a step adds an association with
  `SagaContext.associateWith(property, value)` (one value per property, never removed), a step correlates on its own
  property over all of them, a failure write keeps the failed attempt's additions, and `SagaOutcome.associations()`
  carries them all (Property 56). Rejected: a step that declines an event ("not mine") or a `matching` filter on `@SagaStep`;
  associations already express which instance an event belongs to, and a declining step is the programmatic control
  dropped earlier (no `abort`).

### G-ADOPT-08: Failures are classified only by marker interfaces
- **Description**: `FailureClassification.of` walks the cause chain for `TransientFailure`/`FinalFailure` only;
  `@RetryPolicy` has `retryOn` but no final list, and there is no classifier SPI. A domain that depends only on
  jMolecules cannot implement `core.failure.FinalFailure`, so an unmarked business rejection in an outbox command
  handler counts as transient-by-default on the relay and is retried `max-attempts` times (about 4 to 5 minutes with
  the defaults) before the sender compensates. Interim: every service handler catches the domain's rejection and
  rethrows an application exception that implements `FinalFailure` with the domain exception as its cause. The same
  reasoning as 016: a pure domain should not need Saga Forge types.
- **Origin**: booking-service 0.5.0 assessment SF-14 (2026-11-27).
- **Status**: closed by `specs/022-outbox-failure-policy` (2026-12-05): core `FailureClassifier`/`FailureClassifiers`, consulted before the markers and composed like `DomainTypes`; `ExceptionTypeClassifier` and the starter property `saga-forge.failures.final-types`/`transient-types` plus `FailureClassifier` beans; one classification for steps and the relay (Property 52). The jMolecules example lists its `PaymentDeclined` as final with no Saga Forge type. Was: open, roadmap 022 (failure policy for outbox commands).

### G-ADOPT-09: Scheduled commands cannot be keyed by the sender
- **Description**: `CommandGateway.schedule(command, Instant)` returns a generated `ScheduledCommandId`; there is no
  caller-supplied key, no schedule-if-absent, no reschedule (move the due time) and no cancel by key. A redelivered
  policy schedules twice, and the id must be stored on the aggregate to be cancelled later. Same root cause as
  G-ADOPT-06.
- **Origin**: booking-service 0.5.0 assessment SF-15 (their fit-check item R6, not built in 0.5.0).
- **Status**: closed by `specs/021-sender-command-identity` (2026-12-05): keyed `schedule` (schedule-if-absent),
  `reschedule`, and `ScheduledCommandId.of(type, key)` for cancel and reschedule without storing the handle.

### G-ADOPT-10: One transport-wide retry budget for every outbox command
- **Description**: `saga-forge.transport.max-attempts`, `initial-backoff` and `max-backoff` are global. A remote payment
  provider needs minutes; a local aggregate command needs almost none. Sizing the budget for the remote call forces
  every other handler to classify its failures explicitly (G-ADOPT-08).
- **Origin**: booking-service 0.5.0 assessment SF-16.
- **Status**: closed by `specs/022-outbox-failure-policy` (2026-12-05): `@Command(delivery = OUTBOX, retry = @RetryPolicy(...))` (rule R34) and `saga-forge.transport.commands[<type>].max-attempts`/`initial-backoff`/`multiplier`/`max-backoff`; the global settings stay the default. The fixture and Spring test mode apply the declared budget, not the property (G-022-08). Was: open, roadmap 022.

### G-ADOPT-11: Interplay with Resilience4j is undocumented and untested
- **Description**: applications that already use Resilience4j meet four overlaps: (1) retries multiply, Resilience4j
  attempts times relay attempts (or times `@RetryPolicy` attempts), and Resilience4j waits sleep inside the handler's
  transaction, holding it and the instance lock; (2) two sources decide retryability (`retryExceptions`/
  `ignoreExceptions` and Saga Forge's classification) and can disagree; (3) step `@RetryPolicy` and Resilience4j are
  two in-process retry mechanisms, the difference (step retry rolls back and re-runs the whole unit of work) is not
  stated; (4) look-alike annotations (`@RetryPolicy` beside `@Retry`). They also fit: an open circuit breaker fails
  fast with `CallNotPermittedException`, which, classified transient, lets the relay back off durably. Unverified:
  whether Resilience4j advice runs on a `@CommandHandler` at all, which depends on the runtime invoking the Spring
  proxy (Boot's class proxies suggest yes; no test covers it).
- **Origin**: user discussion, 2026-11-27.
- **Status**: closed by `specs/022-outbox-failure-policy` (2026-12-05): the starter's `Resilience4jFailureClassifier` (`CallNotPermittedException`, `BulkheadFullException` transient; `ignoreExceptions` not mapped), `saga-forge.failures.resilience4j.enabled`; `Resilience4jHandlerAdviceTest` shows a breaker's advice runs once on a class-proxied handler and an open breaker is retried by the budget; startup now refuses an interface-based proxy of a handler host (`SpringHandlerInstanceProvider.verifyInstances`); guide recipe 7 "Resilience4j inside a command handler". Was: open, roadmap 022: classifier SPI open to a starter adapter that classifies `CallNotPermittedException`
  and `BulkheadFullException` transient when Resilience4j is on the class path (never mapping `ignoreExceptions` to
  final: it means "do not retry or count", not "business rejection"); a guide recipe "Resilience4j inside a command
  handler" (timeouts and breakers yes, long retries no, the multiplication rule); a test that Resilience4j advice runs
  on a handler bean. Retry attributes stay framework-owned, never an alias of a Resilience4j annotation. 020 (T044,
  amended 2026-11-30) proves the generic part, that advice on a proxied handler bean runs, and records the JDK-proxy
  outcome; 022 keeps the Resilience4j-specific test and adapter. Result (`TestModeHandlerProxyTest`): CGLIB-proxied
  handler beans run their advice once per handling and an `@Transactional` handler joins the unit of work's
  transaction; a JDK interface proxy is accepted at startup but the first handling fails with
  `BeanNotOfRequiredTypeException` naming the bean, since handler beans are looked up by class.

### G-ADOPT-12: A command failure records only the outermost exception's type
- **Description**: the relay builds `CommandFailure` with `failure.getClass().getName()` (`Relay.report`), and
  `CompensationTrigger`/`OutcomeTrigger` carry that string only, never the exception or its causes. A handler that
  wraps a domain rejection to mark it `FinalFailure` (the G-ADOPT-08 interim) therefore reports the wrapper's type, so a
  compensation cannot map on the domain type; proxies that wrap checked exceptions (Spring's
  `UndeclaredThrowableException`) hide it the same way. booking-service maps wrapper names back to domain types in a
  `RejectionReasons` table. The advice "map through `getCause()`" given on 2026-11-27 was wrong: no exception object is
  available there.
- **Origin**: booking-service SF-19 (2026-11-30); confirmed in source.
- **Status**: closed by `specs/022-outbox-failure-policy` (2026-12-05): `FailureCauses` (types outermost first, at most 16, truncation flag, deciding type) beside `causeType` on `CommandFailure`, `CompensationTrigger`, `OutcomeTrigger` and `SagaFailure`; Postgres V7 `failure_causes`. Was: open, roadmap 022: record the cause chain's types (outermost first), or the type that decided the
  classification, beside `causeType`; with a classifier no wrapper is needed in the first place.

### G-ADOPT-13: A non-saga outbox command that fails for good is reported to no one
- **Description**: the relay reports a failed command only when its `CommandId` is saga-scoped (`Relay.reportable`);
  any other outbox command is set aside, visible only to operators, telemetry (`saga_forge.command.failures`) and the
  transport's set-aside queries. A policy that sends an outbox command cannot learn that it was rejected. booking-service's
  interim is immediate (in-unit-of-work) delivery, which has a trap: outside a saga `send` runs in a standalone unit of
  work that joins the caller's Spring transaction (`SpringTransactionBoundary`, `PROPAGATION_REQUIRED`), and a failing
  handler marks it rollback-only before rethrowing (`EngineCommandGateway.sendWithin`), so a transactional
  `@ApplicationModuleListener` that catches the rejection cannot record it in the same transaction (reasoned from code;
  no test). The interim that works today without that trap: the handler records the rejection as a domain event instead
  of throwing (as `Order` records `StockUnavailableEvent`).
- **Origin**: booking-service SF-20 (2026-11-30); confirmed in source. Relates to G-DOC-03 point (3), which applies
  outside sagas as well.
- **Status**: closed by `specs/022-outbox-failure-policy` (2026-12-05): `core.command.CommandFailed`, stored in the set-aside transaction for a non-saga command given up on, delivered through the outbox to no saga, once (Property 53), carrying the (keyed) command id, type, classification, causes and attempts; `saga-forge.command-failed-events.enabled`; fixture `expectCommandFailed`, Spring test mode delivers it to `@EventListener`s. Was: open, roadmap 022: report a non-saga command's final failure to the application, as a framework event
  delivered like outcome events, carrying 021's sender key so the sender can correlate it. 020 (amended 2026-11-30)
  tests the rollback-only trap under Postgres (T043) and in test mode (T021 (d)), and lets a context test see a
  set-aside non-saga command (`expectCommandSetAside`, FR-017a). Confirmed 2026-11-30: `ImmediateSendRollbackContainerTest`
  (starter, Postgres) and `TestModeTransactionsTest` (d) (both transaction managers) both end in
  `UnexpectedRollbackException` when a transactional caller swallows a failing immediate send.

## Adopter feedback (booking-service 060 migration, 2026-12-02)

Found while booking-service migrated every saga to 0.6.0 (its spec 060, PR gkosharovdev/booking-service#74). Triage and
targets in `.specify/memory/roadmap.md` ("Triage of the 060 findings").

### G-ADOPT-14: Model collection fails on any bean type whose methods cannot be resolved
- **Description**: `SagaModelCollector.collect()` calls `isModelClass` on the type of every bean definition, and
  `isModelClass` calls `getDeclaredMethods()`. A third-party bean whose signatures name a class missing from the class
  path throws `NoClassDefFoundError` out of `collect()`, and the whole context fails, although the application never
  calls that code. The package scan already tolerates this (`DomainTypeFilter` treats a `LinkageError` as "not a
  candidate", G-016-01); the bean loop does not. Confirmed on master (2026-12-02).
- **Origin**: booking-service SF-21, issue #34 (springdoc 2.8.4 against Spring Data 4.1).
- **Status**: closed for 0.6.1 (2026-12-03, branch `fix/0.6.1-collector-and-health`; `SagaModelCollector.isModelBean`,
  `SagaModelCollectorTest` with a class loader that hides a signature's type). Was: open, bug, patch 0.6.1: treat a
  `LinkageError` or `TypeNotPresentException` from a bean type outside the
  scanned packages as "not a model class" and log it naming the bean and type; inside the scanned packages keep
  failing startup with a `SagaForgeConfigurationException` naming the class. The bean loop itself stays (008 FR-002
  finds handler beans registered outside the packages).

### G-ADOPT-15: A set-aside message turns the application's root health DOWN
- **Description**: `SagaForgeHealthIndicator.doHealthCheck` reports `DOWN` while any message is `SET_ASIDE` (008
  FR-020), and Spring Boot puts every contributor in the root `/actuator/health`. One poisoned command fails deploy
  gates and container health checks until an operator acts; Spring Boot 4 can only disable the contributor or define a
  separate group, not drop it from the root. A set-aside message is a business-level alert, already covered by the
  message-store gauge (`saga_forge_message_store_messages{saga_forge_message_status="SET_ASIDE"}`, guide "Alerts"). Confirmed on master (2026-12-02).
- **Origin**: booking-service SF-22, issue #35.
- **Status**: closed for 0.6.1 (2026-12-03, branch `fix/0.6.1-collector-and-health`; `SagaForgeHealthIndicator.ATTENTION`,
  `ActuatorTest` checks Boot's default aggregator and the opt-in order). Was: open, bug (wrong default), patch 0.6.1
  with a "Changed" note: the indicator reports a custom status (proposed `ATTENTION`) with the `setAside` detail. Spring Boot's `SimpleStatusAggregator` ignores statuses missing
  from `management.endpoint.health.status.order` (checked against 4.1.3), so the root stays `UP` by default, as it
  already does for `DEGRADED`; a host that wants the old behaviour adds the status to the order and maps it to 503.
  Leaderless (`DEGRADED`) takes precedence over set-aside. No new Saga Forge property.

### G-ADOPT-16: No operator route to list, redeliver or discard set-aside messages
- **Description**: `MessageStoreQueries.redeliver` (007 FR-023) and `find(MessageQuery)` exist in Java only. The
  `sagaforge` endpoint has a single `@ReadOperation` (counts, leadership); 015 added operator writes only for saga
  instances (`sagas` endpoint). Operators fall back to SQL copied from `PostgresMessageStore.redeliver`, which skips the
  relay signal and records no operator. Redelivery leaves no trace of who asked for it in any store. G-008-02 (closed
  by 015) covered instances only; its redelivery half was never built.
- **Origin**: booking-service SF-23, issue #36.
- **Status**: closed by `specs/023-message-operations` (2026-12-06): `MessageOperations` (list, find, redeliver,
  discard with an `OperatorRequest`), the operator recorded on the message, the relay signalled on a redelivery, the
  starter's `sagamessages` endpoint and the fixture's `messages()`. Remaining limits: G-023-01 to G-023-07.

### G-ADOPT-17: An outbox command's handler always runs inside a database transaction
- **Description**: `CommandReceiver.receive` runs the handler in a unit of work of its own and marks the message
  consumed in that unit of work's transaction (`OutboxCommand.inTransaction`). A handler that calls a remote API holds
  a pooled connection, idle in transaction, for the call; at most `saga-forge.transport.workers` (default 4) at once.
  `@CommandHandler` has no attributes. The guide's recipe 4 ("Outbox commands") presents an outbox command as the answer
  to "a slow card charge" without saying the handler still runs in a transaction. Confirmed on master (2026-12-02).
- **Origin**: booking-service SF-24, issue #37.
- **Status**: open. Documentation now (recipe 4 and the 022 Resilience4j recipe: what the handler's transaction holds,
  the bound, timeouts, `CommandId` as the provider key); 022 tests whether a lazily connecting `DataSource`
  (Spring's `LazyConnectionDataSourceProxy`) keeps the connection out of a service handler's remote call. An API for a
  call outside the transaction (a two-phase handler) is deferred until an adopter shows connection pressure;
  `@CommandHandler(transaction = NONE)` is rejected: it splits the consumed mark from the handler's writes, so local
  effects become at-least-once and recorded events have no unit of work.
- **Result (022, 2026-12-05)**: `LazyConnectionContainerTest` (starter, Postgres) holds a service handler in its remote
  call and reads `pg_stat_activity`: through the pooled `DataSource` the handler pins one connection (`active` 1) but
  opens no database transaction (`idle in transaction` 0), since pgjdbc sends `BEGIN` with the first statement;
  through a `LazyConnectionDataSourceProxy` it holds none. Documented in recipe 7. The status stays open for the
  deferred two-phase handler API.

### G-ADOPT-18: `SagaFailed` for a step failure carries no cause chain
- **Description**: 022 put `FailureCauses` on `CommandFailed`, `CompensationTrigger`, `OutcomeTrigger` and `SagaFailure`
  (stored in `saga_instance.failure_causes` since V7), but the outcome event `SagaFailed` carries only `causeType`. For
  `FailurePhase.STEP` it has no trigger, so a listener cannot read the chain or `decidingType()`.
- **Origin**: booking-service SF-25 (P3), 0.7.0-SNAPSHOT migration report, 2026-12-05.
- **Status**: accepted, target 0.7.0 if it lands before the tag, else 0.7.1. Add a `causes` component to `SagaFailed`
  filled from the instance's `SagaFailure` (no schema change: the instance row already holds it); a stored outcome
  payload without the field decodes as `FailureCauses.unknown(causeType)`. Keep the old constructor and `inStep`
  overload.

### G-ADOPT-19: A keyed schedule after a cancel of the same key stores nothing, silently
- **Description**: 021 D2 keeps a key used while its message is retained in any status, CANCELLED included. So
  `cancel(handle)` followed by `schedule(command, at, sameKey)` returns the old handle, stores nothing and logs only
  `saga.command.duplicate` at INFO: a withdrawn deadline set again for the same due date is lost. A migration from an
  application table that deleted the key on cancel changes behaviour silently.
- **Origin**: booking-service SF-26 (P2), 2026-12-05. Not hit there (its keys contain a due date that only moves later).
- **Status**: closed 2026-12-06 (0.7.0). Decision change to 021 D2 (spec, contracts A3b and F5 revised): a keyed append whose stored message is
  CANCELLED revives that message (same id, new payload, due time, metadata and trace context, attempts 0, status
  waiting) instead of being dropped. A cancelled message was never handled (cancel acts only on a waiting, unleased
  message), so storing it again doubles no effect; a handler that ran a failed attempt before the cancel sees the same
  `CommandId` again. The handle stays valid, so `reschedule`/`cancel` by handle keep working. Postgres: `ON CONFLICT
  (message_id) DO UPDATE ... WHERE status = 'CANCELLED'`; the in-memory store and the fixture's `LoopBackTransport`
  likewise; `ModulithMessageStore` has no CANCELLED messages (no scheduling). Unkeyed appends (deadlines) unchanged.
  Rerunning a handled command within retention stays a repeat (D2): that is the purpose of the key. The runtime's
  unit of work also releases its in-batch keyed claim on cancel, and a cancel of a keyed command in the batch also
  cancels a stored one with the same id, so cancel then schedule in one unit of work stores the second. Tests:
  `MessageStoreContract` (in-memory and Postgres), `KeyedCommandTransportTest.cancelByKey`, `KeyedCommandFixtureTest`.

### G-ADOPT-20: `CommandFailed` can be correlated only by recomputing keyed ids
- **Description**: `CommandFailed` carries the keyed `CommandId` but not the `IdempotencyKey`, and a name-based id cannot
  be reversed. A listener finds its business case by recomputing `CommandId.keyed(type, key)` for every candidate. The
  guide's failure-classification page recommends exactly that, which assumes the listener knows the id.
- **Origin**: booking-service SF-27 (P3), 2026-12-05.
- **Status**: accepted, target 0.9.0 (missed the 0.8.0 tag). Store the key parts with a keyed message (`PayloadCodec` today writes only
  `"keyed": true`) and carry them on `CommandFailed` as an optional `IdempotencyKey`; document that key parts are stored
  and shown, so they must not hold personal data (as G-019-06 for metadata). Kafka must carry them too (G-021-04).

### G-ADOPT-21: A command's class name is part of its persisted identity
- **Description**: `CommandId.of`/`keyed` and `ScheduledCommandId.of` hash the command's fully qualified class name,
  and `saga_message_store.payload_type`, `CommandFailed.commandId.commandType` and `saga_instance.saga_type` store
  class names. Moving a command class orphans its scheduled deadlines (cancel and reschedule miss), breaks keyed dedup
  and makes stored messages unreadable.
- **Origin**: booking-service SF-28, 2026-12-08. Also missed by the report: `source_saga_type`,
  `CompensationTrigger.eventType`/`commandType`, `OutcomeTrigger.commandType`, `DeadlineReached.sagaType`, ordering
  keys, step names in `steps` and history, aggregate class names in history, exception type columns.
- **Status**: closed 2026-12-08 by `specs/024-stable-message-names` (target 0.9.0): `name` on `@Command`,
  `@DomainEvent` and `@Saga`, defaulting to the class name (ids of unchanged applications identical), a `MessageTypes`
  registry for reading, rules R35/R36, Property 55, guide page `renaming.md`. No aliases (G-024-01).

### G-ADOPT-22: An outcome listener cannot name the business request the failed saga handled
- **Description**: `SagaOutcome` carries only associations, so a `SagaFailed` translator that must refuse the request
  the instance handled (kept in `SagaContext`) knows only the association value. booking-service works around it with
  a "refuse whatever reopen is pending" command, which only works while at most one request per booking is pending.
- **Origin**: booking-service SF-29 (P2), 2026-12-14.
- **Status**: closed by `specs/025-additional-associations` with G-ADOPT-07 (target 0.10.0): the saga associates itself
  with `changeRequestId`, which then appears in `associations()`, also of `SagaFailed` and `SagaCompensated`. Outcome attributes
  (`@Saga(outcomeAttributes)`) rejected: a second route for the same data, and outcome events stay free of context
  values (011 D6).

### G-ADOPT-23: Moving a saga has no check for its stored names and step event types
- **Description**: 024 makes names stable but nothing fails the build when a stored type changes (a move without
  `name`, a step that takes another event type). booking-service keeps its own ArchUnit test and a text file of stored
  names. The engine's behaviour for a changed step event type was undocumented.
- **Origin**: booking-service SF-30 (P3), 2026-12-14.
- **Status**: accepted 2026-12-14. Part 1 (document what happens to running instances and to stored events no step
  takes) done in 0.9.1, `renaming.md` "Changing the event a step takes". Part 2, a `saga-forge-test` utility that lists
  stored saga, command and event names and each step's event type and compares them with a checked-in file, targets
  0.10.0 beside 025. Part 3, a startup warning for waiting messages or open instances no step takes, is G-024-06
  (deferred).

## Saga outcome events (011)

### G-011-01: Saga steps cannot react to another saga's outcome
- **Description**: 011's outcome events (completed, failed, compensated) reach application
  listeners, policies and transport subscribers, but no saga step: the scanner rejects a step whose parameter is not a
  domain event, and the runtime routes an outcome event to no saga. Starting a follow-up saga when another ends, or
  continuing one on another's failure, needs new scanner rules (steps on framework events, a filter naming the source
  saga type, since Property 11 allows one step per event type) and correlation on the ending instance's association.
- **Origin**: `specs/011-saga-outcome-events/spec.md` Clarifications (user, 2026-11-20).
- **Status**: open (deferred to its own spec).

### G-011-02: "Requires intervention" is an observer's judgement recorded as a saga status
- **Description**: 006 ended an instance whose compensation failed in the terminal status `REQUIRES_INTERVENTION`. A
  saga cannot know that it needs a person; an observer decides that from the failures it sees and the time spent
  (user, 2026-11-20).
- **Origin**: `specs/011-saga-outcome-events/spec.md` Clarifications.
- **Status**: closed by `specs/011-saga-outcome-events` (2026-11-20): renamed to `COMPENSATION_FAILED` (status,
  handling outcome, telemetry value `compensation_failed`), the redundant history kind removed,
  `schema-upgrade-011.sql` (spec FR-019 to FR-022).

### G-011-03: Exceptions handed back to callers keep raw failure messages
- **Description**: 011 cleans every failure text Saga Forge stores, logs or puts on spans, but the exceptions it hands
  back (`EventHandlingException` causes, exceptions rethrown from `CommandGateway.send`) are the application's own
  objects and keep their messages (FR-026). An application that logs them logs whatever they contain.
- **Origin**: `specs/011-saga-outcome-events/research.md` §10.
- **Status**: closed (withdrawn, 2026-11-20): failure-text cleaning was dropped from 011, so the design it
  described will not be built (G-ADOPT-03).

### G-011-04: The redactor is configured separately for runtime and transport in hand-assembled hosts
- **Description**: `SagaRuntime.Builder` and `InMemoryTransport.Builder` each take a `FailureMessageRedactor`. The
  starter passes one bean to both; a host that assembles them by hand can configure two different rules, and nothing
  checks that they agree.
- **Origin**: `specs/011-saga-outcome-events/research.md` §9.
- **Status**: closed (withdrawn, 2026-11-20): failure-text cleaning was dropped from 011, so the design it
  described will not be built (G-ADOPT-03).

### G-011-05: Failure messages stored before the upgrade are not cleaned
- **Description**: the 011 redactor applies to new failures only (FR-027). Instances, lifecycle history and delivery
  failures written by 0.1.0 keep their raw text; there is no rewrite tool.
- **Origin**: `specs/011-saga-outcome-events/spec.md` FR-027.
- **Status**: closed (withdrawn, 2026-11-20): failure-text cleaning was dropped from 011, so the design it
  described will not be built (G-ADOPT-03).

### G-011-06: A status write's outcome batch reuses the rolled-back unit of work's id
- **Description**: contracts/outcome-events.md O4 says the `FAILED`, start-compensation and failed-compensation
  writes hand on their batch "with that unit of work's own id". As built, `RecordFailure`, `StartCompensation` and
  `RecordCompensationFailure` run `UnitOfWork.forInstance(..., about)` with the correlation of the attempt that
  rolled back, so the batch carries that attempt's `unitOfWorkId`. It is still unique (the rolled-back attempt stored
  nothing), but logs and spans show one id for two transactions.
- **Origin**: `specs/011-saga-outcome-events` implementation (T018, T035).
- **Status**: open; decide whether status writes get a fresh id, then align the contract or the code.

### G-011-07: The fixture collects outcome events instead of delivering them
- **Description**: the in-memory transport delivers an outcome event to the runtime, which returns an empty report;
  the fixture's `LoopBackTransport` only collects it for `EventResult.outcomeEvents()`, so `EventResult.reports()`
  has one report fewer than a real transport would produce. No saga can react to an outcome event, so handling is
  unaffected.
- **Origin**: `specs/011-saga-outcome-events` T052.
- **Status**: accepted (revisit with G-011-01).

### G-011-08: Contract C3 names a transport listener API that does not exist
- **Description**: contracts/outcome-events.md C3 mentions `InMemoryTransport.Builder.listener`; the transport's
  delivery callback is `InMemoryTransport.onDelivered(Consumer<StoredMessage>)`, which the starter's after-delivery
  bridge uses. The guide documents `onDelivered`.
- **Origin**: `specs/011-saga-outcome-events` T055.
- **Status**: open (spec-text fix only).

## Outbox command failure feedback (012)

### G-012-01: A failed command sent by a compensation cannot correct a COMPENSATED instance
- **Description**: a compensation's outbox command (a refund, say) that fails finally or exhausts after the instance
  already ended `COMPENSATED` leaves it `COMPENSATED`, with a diagnostic only. The saga reports an undo that did not
  fully happen. Terminal statuses never move, so the fact reaches only the logs and the set-aside command.
- **Origin**: `specs/012-outbox-command-failure-feedback/spec.md` Clarifications (user, 2026-11-24).
- **Status**: accepted (revisit with the operations API, roadmap 015).

### G-012-02: A completed saga is not told that one of its commands failed
- **Description**: a fire-and-forget outbox command whose failure arrives after its saga ended `COMPLETED` is ignored
  with a diagnostic. Telling a completed saga, or starting follow-up work, needs steps on
  framework events (G-011-01).
- **Origin**: `specs/012-outbox-command-failure-feedback/spec.md` Assumptions.
- **Status**: open (deferred with G-011-01).

### G-012-03: No saga step can react to a failed command
- **Description**: 012 ships only the default reaction (compensate every committed step). A `@StartCompensation` step
  that takes the failure report, to record a named business outcome, needs the scanner to accept steps on framework
  events, which is G-011-01.
- **Origin**: `specs/012-outbox-command-failure-feedback/spec.md` Clarifications (user, 2026-11-24).
- **Revisit with it**: 012 hands the report to the runtime as a value through `CommandReceiver.receiveFailure` (a
  recoverer that borrows the relay's set-aside transaction), not as a failure reply message as Eventuate Tram does
  (research §1 and §2). The user chose the callback on 2026-11-24. If steps may take the report, reconsider a routed
  failure message, which such a step would need.
- **Status**: open (deferred with G-011-01).

### G-012-04: A crash after the reaction's first commit leaves no report to redeliver
- **Description**: the reaction to a failed step-sent command commits the compensation start and the set-aside
  together, then runs each compensation in a unit of work of its own. A crash between those commits leaves the
  instance `COMPENSATING` and the message set aside, so no redelivered report resumes it; the next event for the
  instance does (`CompensationFaultInjectionTest.commandFailureCrashThenResume`). Same limit as G-006-05.
- **Origin**: `specs/012-outbox-command-failure-feedback` T032.
- **Status**: updated by `specs/015-saga-operations` (2026-11-26): the interrupted compensation no longer waits for the next event; a recovery sweep resumes it after `stallAge`. Was: accepted (revisit with G-006-05, roadmap 015).

### G-012-05: The fixture redelivers a failing outbox command at once
- **Description**: `SagaFixture`'s loop-back transport delivers a failing outbox command again straight away, up to
  `outboxCommandAttempts`, with no backoff and without advancing `FixtureClock`; the in-memory transport waits its
  backoff between attempts. Instances, commands and outcome events still match (`OutboxCommandFailureParityTest`).
- **Origin**: `specs/012-outbox-command-failure-feedback` T038.
- **Status**: accepted.

## Saga deadlines (017)

### G-017-01: No deadlines or scheduled commands with Spring Modulith interop
- **Description**: under `saga-forge.transport.modulith-interop` the transport's messages live in Modulith's event
  publication registry, which has no due time. `ModulithMessageStore` reports `supportsScheduling() == false`, a saga
  that declares a deadline fails startup, and `DeadlinesRequireOwnLogFailureAnalyzer` tells the user to switch interop
  off. `CommandGateway.schedule` throws `UnsupportedOperationException` there.
- **Origin**: `specs/017-saga-deadlines` research R13, FR-006.
- **Status**: accepted (2026-11-26, user: a common outbox with Modulith is not a goal; applications with deadlines
  run Saga Forge's own log). Since 014 the starter picks the own log when the model declares a deadline and the property
  is not set (`ModulithInteropConfiguration`, log `saga.transport.modulithInterop.skipped`, `DeadlineInteropDefaultTest`);
  an explicit `true` still fails startup.

### G-017-02: One running instance per message store, also for deadlines
- **Description**: due messages are leased by the one relay, like every message (G-007-09). Two running instances may
  both deliver a due deadline; the runtime's open-deadline check makes the second delivery `IGNORED` only after the
  first committed.
- **Origin**: `specs/017-saga-deadlines` spec (taken ahead of 013 by decision).
- **Remark**: 013 (active/standby relay) must keep leasing due messages under its leader lease.
- **Status**: closed 2026-11-26 by `specs/013-active-standby-relay`: due messages are leased by the leader only, under
  the fencing token; `MultiInstanceDeadlineContainerTest` covers deadlines due before, during and after a handover, a
  cancel appended on the standby and a scheduled command.

### G-017-03: Overdue messages are delivered in stored order, not due order
- **Description**: after downtime the relay leases overdue messages by log position, so two deadlines that both came due
  while the application was down may run in the opposite order of their due times. Each runs at most once.
- **Origin**: `specs/017-saga-deadlines` research R11; SC-004 amended accordingly.
- **Status**: accepted.

### G-017-04: Deadline latency is bounded by the relay's poll interval
- **Description**: nothing wakes the relay at a due time; a due message is picked up on the next poll
  (`saga-forge.transport.poll-interval`), later when the relay is busy.
- **Origin**: `specs/017-saga-deadlines` research R10.
- **Status**: accepted.

### G-017-05: A deadline leased before its cancel is delivered and ignored
- **Description**: `MessageStore.cancel` only cancels messages not yet leased. A deadline the relay leased just before
  the awaited event closed it is still delivered; the runtime finds it no longer open and reports `IGNORED`
  (`saga.deadline.ignored`, reason `NOT_OPEN` or `NOT_RUNNING`). Costs one delivery, runs no step
  (`DeadlineInterleavingPropertyTest`).
- **Origin**: `specs/017-saga-deadlines` research R3.
- **Status**: accepted.

### G-017-06: A scheduled command is not cancelled when its saga ends
- **Description**: only deadlines close when the instance leaves `RUNNING`. A command scheduled with
  `CommandGateway.schedule` runs at its due time whatever the saga's status; the saga must keep its
  `ScheduledCommandId` in `SagaContext` and cancel it itself. A failure of such a command reported after the saga ended
  is ignored like any outbox command's (G-012-01, G-012-02).
- **Origin**: `specs/017-saga-deadlines` FR-007 (no tie between scheduled commands and the instance); T050.
- **Status**: accepted.

### G-017-07: A deadline delivery does not resume a COMPENSATING instance
- **Description**: an event for a `COMPENSATING` instance resumes its compensation (006), but a `DeadlineReached` for
  one is `IGNORED` (`NOT_RUNNING`) and resumes nothing, so it does not help with G-006-05 / G-012-04.
- **Origin**: `specs/017-saga-deadlines` FR-013 (a deadline never runs a step outside `RUNNING`); implementation
  (`RunSteps.admit`, `DeadlineDelivery`).
- **Status**: updated by `specs/015-saga-operations` (2026-11-26): a `COMPENSATING` instance a deadline cannot resume is resumed by a recovery sweep after `stallAge`. Was: accepted (revisit with roadmap 015, saga operations).

### G-017-08: Deadline and scheduling details decided during implementation
- **Description**: (a) A timeout step may run more than once per instance when its deadline is started again, so its
  commands get a `CommandId` with an occurrence key (the deadline id) and R24 was relaxed to let several steps start
  the same name. (b) A deadline re-armed by its own timeout step counts from the delivery time, not the old due time.
  (c) Scheduled outbox commands skip the per-step duplicate check that immediate outbox commands get: their identity is
  the scheduled message id. (d) The transport's `saga_forge.message.not_before` span attribute is set only on a
  message's first delivery attempt.
- **Origin**: `specs/017-saga-deadlines` implementation (T020 to T041).
- **Status**: accepted (recorded so later specs do not rediscover them).

### G-017-09: The fixture duplicates the message store's scheduling
- **Description**: `SagaFixture`'s `ScheduledMessages` re-implements due times, cancel and rollback for its loop-back
  transport, beside `InMemoryMessageStore`; `DeadlineParityTest` keeps them in step. `when(event)` never delivers
  merely-due messages; only `whenTimeElapses`/`whenTimeReaches` do. Same posture as G-009-02.
- **Origin**: `specs/017-saga-deadlines` T037 to T041.
- **Status**: accepted (with G-009-02).

### G-017-10: No Spring example or Spring container test for deadlines
- **Description**: T047 was not done. `saga-forge-example-spring` hosts only `OrderProcessingSaga`, whose stock answer
  arrives in the same unit of work, so a deadline there could never come due and would be an artificial example.
  Restart-before-due (SC-001) is proven at module level by `DeadlineRestartContainerTest` (Postgres, about 6 minutes
  with the 10k overdue-deadline case) and the starter wiring by `DeadlineWiringTest`, but no Spring Boot application
  test restarts with an open deadline.
- **Origin**: `specs/017-saga-deadlines` T047 (skipped, 2026-11-25).
- **Remark**: add it when the Spring example hosts the checkout sagas.
- **Status**: open.

## Active/standby relay (013)

### G-013-01: A message appended on a standby waits for the leader's poll
- **Description**: `Outbox.committed` wakes only the relay of the instance that committed. On a standby it wakes
  nothing that delivers, so the leader picks the message up on its next poll, up to `saga-forge.transport.poll-interval`
  (500 ms by default) later than a message appended on the leader itself.
- **Origin**: `specs/013-active-standby-relay` research (no cross-instance wake-up, e.g. Postgres `LISTEN`/`NOTIFY`).
- **Status**: accepted; revisit if latency on standbys matters to an adopter.

### G-013-02: Delivery throughput of one relay; no partitioned leasing
- **Description**: only the active relay delivers, so delivery throughput does not grow with the number of instances.
  Partitioned leasing by ordering key (Axon-style segments, Kafka-style partitions) is not implemented.
- **Origin**: `specs/013-active-standby-relay` spec, Out of scope; research R1.
- **Remark**: scale-out delivery is the Kafka transport's job (Principle IV keeps the in-memory transport narrow).
- **Status**: accepted.

### G-013-03: Takeover timing depends on the instances' clocks
- **Description**: expiry is compared with the acquiring instance's clock, and a leader distrusts its lease by its own
  clock. Clock skew between instances shortens or lengthens takeover; it never lets two relays lease at once, because
  the store checks the fencing token on every lease (and in Postgres holds the leader row `FOR SHARE` for the lease
  transaction).
- **Origin**: `specs/013-active-standby-relay` research R4, R5, FR-007.
- **Status**: accepted; keep instance clocks synchronised (NTP) for predictable takeover.

### G-013-04: The "committed on the old leader, redelivered by the new one" case is not forced in a test
- **Description**: `MultiInstanceAcceptanceTest.crashHandover` cuts the leader's connections and checks every saga
  completes exactly once, but does not force a message whose unit of work committed on the old leader before its
  consumed mark to be redelivered by the new one (reported `DUPLICATE`). The single-process restart tests (007) cover
  that path.
- **Origin**: `specs/013-active-standby-relay` T028 (implementation, 2026-11-26).
- **Status**: open (test gap).

### G-013-05: A failover between creation write and first unit of work strands the start
- **Description**: a leader that crashes after a saga's creation write and before its first unit of work committed
  leaves the instance `CREATED`; the new leader redelivers the start event, which is rejected as a duplicate (G-ENG-05,
  G-007-03). Failover makes the window reachable by a crash of one instance among several, not only by a restart.
- **Origin**: `specs/013-active-standby-relay` T028 (flaky `crashHandover` until every saga was started before the cut).
- **Remark**: fixed together with G-ENG-05 (roadmap 015, saga operations).
- **Status**: closed by `specs/015-saga-operations` (2026-11-26), with G-ENG-05: the start event's redelivery on the new leader adopts the stranded instance. Was: open.

### G-013-06: The SC-001 burst runs about 95 s per run
- **Description**: `MultiInstanceAcceptanceTest.burstThroughBothInstances` (10,000 messages through two instances) takes
  about 95 s per run, so it runs once by default; `-Dsaga-forge.sc001.runs=N` repeats it.
- **Origin**: `specs/013-active-standby-relay` T024 (implementation, 2026-11-26).
- **Status**: closed 2026-11-26. The time was the test's connections, not the relay: `PostgresTestSupport.newDataSource()`
  is a `PGSimpleDataSource`, a new physical connection per `getConnection()`. With a Hikari pool (test scope,
  `PostgresTestSupport.newPooledDataSource`) in `Replica`, `PostgresTransportHarness` and the 10k restart test, one run
  takes about 9 s, `DeadlineRestartContainerTest.overdueBacklog` about 34 s instead of about 5 min, and the whole Postgres
  container suite about 1.5 min. Volume tests over Postgres should use a pooled `DataSource`, as an application does.

## Publish once (014)

### G-014-01: No per-aggregate order across Saga Forge's log and Modulith's registry
- **Description**: with interop off, Saga Forge's message log orders the events it stores per aggregate
  (`@AggregateIdentifier`), and Modulith's registry delivers its publications by its own semantics. Nothing orders an
  event in one against an event in the other. An application that sends one aggregate's events to an external broker
  (Kafka) must do so through exactly one of them, keyed by the aggregate id; consumers should check an aggregate version
  rather than rely on partition order (retries and resubmission can reorder). Outcome events are ordered per saga
  instance only (`saga:<sagaId>`), never against aggregate events.
- **Origin**: user discussion, 2026-11-26 (booking-service's Kafka plans).
- **Status**: accepted; state it again for the Kafka transport, per setup.

### G-014-02: Whether the Kafka transport publishes integration events is undecided
- **Description**: Saga Forge's log stores only events some saga handles. Making a Kafka transport the application's
  publisher of all aggregate events (one ordered path per aggregate) would widen Saga Forge from a saga transport to an
  integration-event bus. 014 must not foreclose either answer: same ordering key on every route, Spring code behind
  `Outbox`/`MessageStore`.
- **Origin**: user discussion, 2026-11-26.
- **Status**: open (decide with the Kafka transport spec; scope decision, Principle IV).

### G-014-03: Switching `modulith-interop` on a running system strands in-flight messages
- **Description**: messages in Modulith's registry are not moved to Saga Forge's log, or back, when the property
  changes; an application drains before switching.
- **Origin**: user discussion, 2026-11-26.
- **Status**: open (document; a migration is not planned).

### G-014-04: With `ImmediateDispatchOutbox`, a fanned-out event reaches its source instance as a duplicate
- **Description**: 014's fan-out (Property 47) hands a recorded event its own instance ran in process to the outbox when
  another saga type has a step for it. The transport delivers it with the stored `sourceSagaId`, so the source instance
  gets no result. The hand-assembled runtime's default `ImmediateDispatchOutbox` dispatches through
  `EventDispatcher.dispatch(event)`, which carries no source, so there the source instance reports `DUPLICATE`.
  The same holds for an `EventReceiver` decorator (for example an `EventReceiverCustomizer` wrapper) that forwards only
  `receive(Object)`: the default `receive(Object, String)` drops the source. The fixture's parity suite
  (`FixtureParityTest`) compares against a runtime over `ImmediateDispatchOutbox`, so it has no fan-out case; the fan-out
  is checked by `RecordedEventFanOutFixtureTest` instead.
- **Origin**: `specs/014-publish-once/research.md` R6.
- **Status**: accepted (harmless; `EventDispatcher` not widened for an at-most-once fallback, G-ENG-07).

### G-014-05: An event published in a host transaction waits for the relay's next poll
- **Description**: `Relay.publish` signals the coordinator right after appending, but inside a joined host transaction
  the message becomes visible only at the host's commit, so it is delivered at the next poll (up to `poll-interval`).
  Applies to the inbound route and to `EventPublisher` alike.
- **Origin**: `specs/014-publish-once/research.md` R9.
- **Status**: open (a commit hook on `LocalTransaction` would signal after commit; a core SPI change of its own).

### G-014-06: 014's Postgres container tests were written but not run when 014 was implemented
- **Description**: the session that implemented 014 had no Docker. `PublishOnceContainerTest` (Spring transaction
  commit, rollback, no transaction, over Postgres with Modulith's registry beside the own log) compiles but did not run,
  and neither did the container setups of `TransportAcceptanceSuite.recordedEventFansOut` (Postgres own log, Spring own
  log, Modulith interop) or the Spring example's container test with `OrderPlacement` on `ApplicationEventPublisher`.
  Their logic ran green over in-memory doubles (`PublishOnceTest`, `PlainJavaAcceptanceTest`). Planned tasks not built
  as separate tests: a real Spring Data `@DomainEvents` save inside a handler (T008; covered by a handler publishing
  through Spring in `PublishOnceTest`), a restart between publication and delivery for the Spring route (T007), and the
  Actuator endpoint naming the store chosen for a deadline model (DI4).
- **Origin**: `specs/014-publish-once` implementation, 2026-11-26.
- **Status**: partly closed, 2026-11-26: CI run 45909269287 (commit `0a25f48`) ran the integration job with the
  container suites green: Postgres storage 192 tests, starter 55 (5 skipped, the Modulith scheduling cases, G-017-01),
  among them `PublishOnceContainerTest` (4) and both Spring acceptance setups with `recordedEventFansOut`, and the Spring
  example's 7. The first run (45908109841) had failed on G-014-07. Still open: the three tests not built (a real Spring
  Data `@DomainEvents` save inside a handler, a restart for the Spring route, DI4).

### G-014-07: The inbound listener must not resolve the runtime when Spring creates it
- **Description**: Spring creates every `ApplicationListener` bean as soon as the first event is multicast, which Spring
  Data's mapping context does during startup. `InboundSagaEventListener` first took `SagaRuntime` as a constructor
  argument, so building it built the runtime, whose startup verification looks up the Spring Data repositories still
  being created: a circular reference (`SpringHostSpisContainerTest` failed in CI run 45908109841). It now resolves the
  runtime's event types and the dispatcher on the first published payload (`ObjectProvider` suppliers). Keep any future
  listener bean free of eager runtime dependencies.
- **Origin**: CI on `014-publish-once`, 2026-11-26.
- **Status**: closed, 2026-11-26 (`InboundSagaEventListenerTest.lazyCollaborators`).

### G-017-11: `DeadlineParityTest` can time out under load
- **Description**: the fixture's deadline parity test waits in real time (10 s) for the in-memory transport to deliver
  a lapsed hold. It timed out once in a full local build on 2026-11-26 and passed three times out of three alone.
- **Origin**: `specs/014-publish-once` implementation.
- **Status**: open (watch in CI; a longer wait or a controllable clock in the transport would remove it).

## Marker vocabularies (016)

### G-016-01: An outbox command needs Saga Forge's `@Command` beside jMolecules'
- **Description**: jMolecules' `@Command` has no delivery attribute, so `CommandDelivery.OUTBOX` is declared with Saga
  Forge's `@Command(delivery = OUTBOX)` on the same type (spec D12). The domain then depends on Saga Forge for that type.
- **Origin**: `specs/016-marker-spi-jmolecules` FR-028.
- **Status**: open (a per-type delivery setting outside the domain would remove it; no spec).

### G-016-02: The fixture sees no Spring-published events
- **Description**: `SagaFixture` has no Spring, so events Spring Data publishes on save (`@DomainEvents`) never reach the
  saga in a fixture test; the test registers an `AggregateEventSource` for such an aggregate.
- **Origin**: 016 research R7.
- **Status**: open (related to G-009-01).

### G-016-03: jMolecules defines no event-holding convention
- **Description**: `saga-forge-jmolecules` ships no `AggregateEventSource`; each application writes one for its own
  convention (the example's `OrderEventSource`).
- **Origin**: 016 research R7.
- **Status**: open (ship one if jMolecules standardises a convention).

### G-016-04: `DomainEvents.capture(Runnable)` knows only the built-in markers
- **Description**: outside a unit of work `capture(Runnable)` checks recorded events against `DomainTypes.builtIn()`;
  code capturing jMolecules events calls `capture(DomainTypes, Runnable)`.
- **Origin**: 016 T020.
- **Status**: open.

### G-016-05: Plain-typed identifiers are never links
- **Description**: a `String` or `UUID` member on a jMolecules event or command is not inferred to link an aggregate;
  it needs `@Association`, or the identifier a type implementing `Identifier`.
- **Origin**: 016 FR-016 (clarified: association field only).
- **Status**: open by decision.

### G-016-06: A by-type event is keyed by its identifier type
- **Description**: the in-memory transport keys an event whose link names no aggregate `<identifier type>#<id>`, not
  `<aggregate>#<id>`; R31 makes the identifier type belong to one aggregate, so per-aggregate order holds, but the key
  differs from the same aggregate's named-link events, which are ordered separately.
- **Origin**: 016 research R6.
- **Status**: open (carrying a key computed by the runtime on `NewMessage` would remove it).

### G-016-07: No Modulith-interop or `@TransactionalEventListener` harvest test
- **Description**: `HarvestWithSpringDataTest` covers harvesting over a Spring Data map repository with plain
  `@EventListener`s; the Modulith-interop and `@TransactionalEventListener` variants need a database and were not built.
- **Origin**: 016 T049.
- **Status**: open.

### G-016-08: No equivalence property over invalid variants
- **Description**: Property 48 is tested over valid twin models and generated event sequences; validating generated
  invalid variants against both vocabularies (same violations) is not built.
- **Origin**: 016 T055/T056.
- **Status**: open.

### G-016-09: Package scanning loads each candidate class
- **Description**: scanning a package for a vocabulary's types loads each class (without initialising it) and asks
  `DomainTypes`, because class metadata alone cannot tell an interface-marked aggregate (`AggregateRoot<T, ID>`).
  Large scanned packages pay class loading at startup.
- **Origin**: 016 T023.
- **Status**: open (narrow `saga-forge.scan-packages` to the domain).

## Versioned schema migrations (018)

### G-018-01: No Liquibase changesets
- **Description**: Saga Forge's migrations are Flyway SQL only. A Liquibase changelog would be a second copy of the
  versions to keep in step. Liquibase users apply `schema.sql` and the upgrade scripts and use `initialize-schema=validate`.
- **Origin**: `specs/018-versioned-schema-migrations/spec.md` (out of scope), research.md.
- **Status**: open (on request).

### G-018-02: Detection cannot see data rewrites
- **Description**: version detection compares the catalog only. V2 renames a status in the data; a database whose check
  constraint was changed by hand without the data is detected as V2 and skips the rewrite.
- **Origin**: `specs/018-versioned-schema-migrations/research.md` R6.
- **Status**: open (affects hand-edited schemas only).

### G-018-03: Snapshots are taken on Postgres 16
- **Description**: the `schema-levels/V<N>.json` constraint and index definitions come from `pg_get_constraintdef` and
  `pg_get_indexdef` on `postgres:16-alpine`. Other majors may render a definition differently and report a false
  difference; `Definitions` normalises only whitespace, `public.` and the index name.
- **Origin**: `specs/018-versioned-schema-migrations/research.md` R5.
- **Status**: open: run `SchemaSnapshotTest` and the detection tests on the oldest and newest supported majors.

### G-018-04: Nothing enforces rolling-deploy compatibility of a version
- **Description**: a rolling deploy runs the previous release against the new version. Nothing checks that a new
  migration keeps the previous release working; it is a review rule, and release notes say whether it does.
- **Origin**: `specs/018-versioned-schema-migrations/spec.md` edge cases.
- **Status**: open.

### G-018-05: MySQL and MongoDB migrations
- **Description**: only Postgres ships versioned migrations; the other storage modules don't exist yet.
- **Origin**: `specs/018-versioned-schema-migrations/spec.md` (out of scope).
- **Status**: open (follows the storage modules).

### G-018-06: Schema status only through the `sagaforge` endpoint
- **Description**: `SchemaInitializer.status()` is shown by the `sagaforge` Actuator endpoint, which exists only with the
  in-memory transport; there is no health contributor or metric for the schema.
- **Origin**: `specs/018-versioned-schema-migrations/research.md`.
- **Status**: open.

### G-018-07: A baseline row at version 0 beside the application's tables
- **Description**: Flyway refuses to migrate a non-empty schema without a history table unless `baselineOnMigrate` is on,
  and a Spring Boot application's schema holds its own tables. Saga Forge's migrator therefore always baselines: at the
  detected version, or at `0` when none of Saga Forge's tables exist, so `saga_forge_schema_history` starts with a
  `<< Flyway Baseline >>` row at 0 before V1. In a truly empty schema Flyway writes no baseline row. Found during
  implementation (T020); the guide's schema page shows it.
- **Origin**: `specs/018-versioned-schema-migrations/tasks.md` T020; `FlywaySchemaMigrator`.
- **Status**: accepted.

### G-018-08: Spring Boot's OutputCaptureExtension does not run with the repository's JUnit
- **Description**: `OutputCaptureExtension` fails with `NoSuchMethodError` on `ExtensionContext.Store.computeIfAbsent`
  (JUnit version skew with Spring Boot 4.1's test support). `SchemaValidateModeTest` asserts warnings on the status
  report, whose `describe()` is the logged text, instead of on the log.
- **Origin**: `specs/018-versioned-schema-migrations/tasks.md` T034.
- **Status**: open (align the JUnit version with Spring Boot's, then assert on logs where it matters).

## Process metadata (019)

### G-019-01: A step cannot add or change metadata
- **Description**: an instance's metadata is fixed at its start (019 D2); a step that learns a value later (a tenant
  resolved from the aggregate, say) cannot add it, so later messages and log lines lack it.
- **Origin**: `specs/019-process-metadata/spec.md` D2.
- **Status**: open (revisit with a use case; would need a write in the unit of work and a rule for history).

### G-019-02: No query of instances by a metadata value
- **Description**: operators can read an instance's metadata but cannot list the instances of one correlation id; the
  `metadata` columns have no index.
- **Origin**: `specs/019-process-metadata/spec.md` D10, research R8.
- **Status**: open (would add a `SagaInstanceQuery` filter and a GIN index in a later migration).

### G-019-03: Spring Modulith's own republication threads do not see metadata
- **Description**: under interop the metadata is in Saga Forge's delivery records, not in Modulith's publication
  registry, so a listener that Modulith itself republishes to runs without it (as G-010-03 for traces).
- **Origin**: `specs/019-process-metadata/research.md` R9.
- **Status**: open (accepted).

### G-019-04: `EventReceiver` decorators must forward `receive(EventDelivery)`
- **Description**: the new default method falls back to `receive(event[, source])`, which captures from the thread; a
  decorator that does not forward it loses explicit delivery metadata (014 has the same rule for the source id).
- **Origin**: `specs/019-process-metadata/research.md` R3.
- **Status**: open (documented in the SPI's Javadoc and the guide).

### G-019-05: The Kafka transport must carry metadata
- **Description**: like the trace context (G-010-01), a Kafka transport must put metadata on its records and hand it to
  the runtime through `EventDelivery`.
- **Origin**: `specs/019-process-metadata/research.md` R13.
- **Status**: open (with the Kafka transport).

### G-019-07: The in-memory transport duplicates the runtime's metadata scope handling
- **Description**: the relay captures and restores metadata with its own private helpers (a failing accessor is logged,
  never fails a delivery), mirroring the runtime's package-private `MetadataScopes`. The two copies must keep the same
  rules; a Kafka transport would make a third (see G-007-06 for the relay logic in general).
- **Origin**: `specs/019-process-metadata/tasks.md` T022.
- **Status**: open (move the helper to a shared place when a second transport exists).

### G-019-08: The Spring example has no outbox command
- **Description**: every command of `saga-forge-example-spring` runs in the sending unit of work, so its
  `MetadataContainerTest` proves the MDC across the stored start event, a restart, steps, handlers and the refund
  compensation, but not across an outbox command hop. That hop is covered by the runtime's `MetadataPropagationTest`,
  the transport's acceptance suite and `saga-forge-example`'s `CheckoutMetadataTest` (plain Java).
- **Origin**: `specs/019-process-metadata/tasks.md` T033 (planned with an outbox hop the example does not have).
- **Status**: open (accepted; add one if the Spring example gains an outbox command).

### G-019-09: `CommandInvocation.metadata()` is a new default SPI method
- **Description**: the fixture needs the metadata a handler sees to record it on `RecordedCommand`, so core's
  `CommandInvocation` gained a default `metadata()` (empty), overridden by the runtime. An interceptor written against
  another engine sees empty metadata. Not in the planned contracts; added during T040.
- **Origin**: `specs/019-process-metadata/tasks.md` T040.
- **Status**: open (accepted; record it in contracts/metadata-spi.md).

### G-019-10: Some planned propagation cases had no metadata test (closed)
- **Description**: T020 listed, besides the cases `MetadataPropagationTest` covers (start, later event, in-transaction and
  outbox commands, retry, `@StartCompensation`, operator repair, scope unwinding, `NONE`, a failing accessor), a failed
  outbox command's compensation (012), a recovery sweep (015), a fan-out start (014) and a recorded-event listener inside
  the scope. These paths run through the same `UnitOfWork` restore and `Correlation` stamping, but no test asserts
  metadata on them. Deadlines are covered by the fixture's `FixtureMetadataTest`.
- **Origin**: `specs/019-process-metadata/tasks.md` T020.
- **Status**: closed 2026-11-27. `MetadataPropagationTest` now covers a failed outbox command's compensation, a recovery
  sweep resuming a stalled compensation, a saga started from another saga's recorded event (fan-out, the fixture's
  `LabelSaga`) and an outbox that observes recorded events: each sees the instance's metadata restored, records it on its
  entries and puts the calling thread's state back.

### G-019-06: Metadata is stored and shown unredacted
- **Description**: the application chooses the keys; Saga Forge stores them in three tables and shows them in the
  `sagas` endpoint without redaction or a switch to hide them (relates to G-ADOPT-03).
- **Origin**: `specs/019-process-metadata/spec.md` D10.
- **Status**: open (add an exposure switch if a user needs one).

## Spring context tests (020)

### DEC-020-01: In-memory Saga Forge storage is test-scope only
- **Decision (user, 2026-11-27)**: roadmap 020 may ship in-memory storage, context store and message log for Spring
  context tests, as test-scope code only (Constitution Principle IV). It lives in the new `saga-forge-spring-boot-test`
  module (over the starter and `saga-forge-test`, which stays Spring-free). It is never a `saga-forge.storage.type`
  value, never chosen by the starter's detection, and switched on only by the test mode. When the application has no
  transaction manager, the test mode supplies an in-memory one. The application's own repositories stay the
  application's.
- **Origin**: `specs/020-spring-context-tests/spec.md` D1 to D3.

### G-020-01: Synchronous delivery hides the relay's timing and ordering
- **Description**: the test mode delivers on the committing thread right after commit, so a Spring context test never
  sees poll latency, per-aggregate ordering across concurrent callers, leasing, redelivery after a crash or the relay's
  backoff. Container suites remain the evidence for those.
- **Origin**: `specs/020-spring-context-tests/research.md` R7.
- **Status**: accepted (by design, D5).

### G-020-02: The application's own test doubles are not rolled back
- **Description**: the in-memory transaction manager and the test boundary restore only Saga Forge's state. An
  application double (for example a Spring Data map repository) keeps its writes after a rollback.
- **Origin**: `specs/020-spring-context-tests/research.md` R5, R13.
- **Status**: accepted (document it in the guide).

### G-020-03: G-009-02 remains after 020
- **Description**: 020 reuses the fixture's in-memory parts through `InMemorySagaInfrastructure` and adds no third copy,
  but the runtime's test-jar doubles are still a second copy (Maven cycle).
- **Origin**: `specs/020-spring-context-tests/spec.md` D4.
- **Status**: open (with G-009-02); roadmap "Later": testing follow-ups from 020.

### G-020-04: No application storage, message store or outbox beans in test mode
- **Description**: an application bean of type `StorageProvider`, `SagaContextStore`, `EventDispatcher`, `Outbox` or
  `MessageStore` fails a test-mode context (FR-011). Decorating the outbox is possible only through the starter's own
  post-processing.
- **Origin**: `specs/020-spring-context-tests/research.md` R12.
- **Status**: open (add a decorator hook if a user needs one); roadmap "Later": testing follow-ups from 020.

### G-020-05: Saga Forge transactions are serialised in test mode
- **Description**: the in-memory rollback restores a snapshot, which is not isolated between concurrent transactions,
  so `TestTransactionBoundary` serialises Saga Forge transactions across threads with a 10-second acquisition timeout.
  Concurrency behaviour in a context test therefore differs from Postgres.
- **Origin**: `specs/020-spring-context-tests/research.md` R7.
- **Status**: accepted (revisit with per-transaction write sets if a user needs concurrent context tests).

### G-020-06: The `@SpringBootTest` path is not run in this repository
- **Description**: `@AutoConfigureSagaForgeTest` is exercised through a hand-driven `TestContextManager` and the
  programmatic switch, because the repository cannot run `SpringExtension` (G-008-04). The guide's `@SpringBootTest`
  snippet compiles but does not run here.
- **Origin**: `specs/020-spring-context-tests/research.md` R14.
- **Status**: open (with G-008-04); roadmap "Later": testing follow-ups from 020. Confirmed at implementation: `TestModeAnnotationTest` drives `TestContextManager`
  by hand (customizer, reset listener, context cache); `AnnotatedSample` compiles and is the guide's snippet.

### G-020-07: An application's non-primary `Clock` does not follow the test clock
- **Description**: the test mode's `FixtureClock` is `@Primary`. Application code that injects another `Clock` by name
  or qualifier sees real time, so its deadlines do not move with `whenTimeElapses`.
- **Origin**: `specs/020-spring-context-tests/research.md` R8.
- **Status**: accepted (document it in the guide).

### G-020-08: Asynchronous application listeners run outside synchronous delivery
- **Description**: synchronous delivery works on the calling thread. An `@Async` listener, including Spring Modulith's
  `@ApplicationModuleListener`, runs on the application's task executor, so the call that published the event returns
  before the listener and the saga work it causes (for example a policy that sends a command). A test either configures
  a `SyncTaskExecutor` named `applicationTaskExecutor` or awaits the listener (Modulith's `Scenario`, G-008-01). The
  test mode does not replace the executor itself.
- **Origin**: `specs/020-spring-context-tests/research.md` R7a (amended 2026-11-30); booking-service's policies are
  `@ApplicationModuleListener`s.
- **Status**: accepted (guide recipe; revisit with an opt-in executor switch if adopters ask); Modulith `Scenario`
  support is in roadmap "Later": testing follow-ups from 020.

### G-020-09: A reset restarts saga ids and command ids, which application stand-ins may key by
- **Description**: `SagaFixture.reset()` (and the annotation path's reset before every test method) starts saga ids at
  `saga-1` and command ids again, so an application stand-in that keys its records by a `CommandId` (an idempotency
  key) or a saga id sees the same key again in the next test of a shared context, and may treat a new charge as a
  duplicate. The application's doubles are not reset (G-020-02). The Spring example's context test therefore runs its
  scenarios without a reset between them.
- **Origin**: `specs/020-spring-context-tests` implementation (T024), 2026-11-30.
- **Status**: accepted, narrowed by 021 (2026-12-05): key-derived ids are the same before and after a reset, so a
  stand-in keyed by `commandId.value()` of a keyed send sees the same key only for the same business intent;
  position-based saga ids and command ids still restart (revisit with an id offset per reset if adopters ask).

### G-020-10: An `Outbox` bean that is also the `EventDispatcher` loses its dispatcher type in the starter
- **Description**: the starter's `ApplicationEventsConfiguration` post-processes every `Outbox` bean into an
  `ApplicationEventPublishingOutbox`. A single bean that implements both `EventDispatcher` and `Outbox` (as the
  fixture's loop-back does) therefore stops being an `EventDispatcher`, and the runtime assembly fails with "No Saga
  Forge transport was assembled". Hand-assembled transports must register the two roles as separate beans. Found while
  wiring the production-comparison context in `TestModeMisconfigurationTest`.
- **Origin**: `specs/020-spring-context-tests` implementation (T034), 2026-11-30.
- **Status**: closed by `specs/022-outbox-failure-policy` (2026-12-05): `ApplicationEventPublishingOutbox.wrap` keeps a bean that is also the `EventDispatcher` as the dispatcher and refuses any other combination with a `SagaForgeConfigurationException` naming the bean and the two-bean rule (`ApplicationEventPublishingOutboxWrapTest`). Was: open, roadmap 022 (narrow the post-processor to keep the other interfaces, or name the two-bean rule at
  startup).

### G-020-11: Test-mode ordering and example repository notes (implementation decisions)
- **Description**: (1) `SagaForgeTestAutoConfiguration` runs before Boot's `TransactionAutoConfiguration`, whose
  `@EnableTransactionManagement` is conditional on a `TransactionManager` bean; ordered after it, `@Transactional` was
  inactive in a context with only the in-memory manager. (2) With Spring Data JDBC and keyvalue on the class path,
  strict repository mode leaves a `@Table` entity to JDBC, so the Spring example declares its map repository through
  `KeyValueRepositoryFactoryBean` (research R13 named `@EnableMapRepositories`), with a template that turns a keyvalue
  insert into an update, since keyvalue leaves `@Version` null. (3) The jMolecules example's repository is plain JDBC,
  so its context test replaces it with an in-memory subclass under the same bean name; the subclass carries no
  `@AggregateLoader`/`@AggregateSaver`, or the scanner sees two loaders. (4) Test configuration in a component-scanned
  package is passed as a source, never annotated `@Configuration`.
- **Origin**: `specs/020-spring-context-tests` implementation, 2026-11-30.
- **Status**: decided (recorded).

### G-020-12: `SagaFixture.instance(...)` fails on an ambiguous lookup
- **Description**: the lookup returned the "most recent" match, which the frozen test clock tied on `createdAt`, so it
  could return the older instance. It now fails with `SagaExpectationError` naming every match when more than one
  instance of the type is associated with the value (FR-018), in standalone and attached mode; callers use
  `operations().findByAssociation(...)` to see them all. Behaviour change for fixture tests that relied on the old pick.
- **Origin**: `specs/020-spring-context-tests` implementation (T033), 2026-11-30.
- **Status**: closed (fixed; noted in `saga-forge-test/README.md`).

## Sender-supplied command identity (021)

### G-021-01: A dropped duplicate's payload is not compared
- **Description**: a keyed send or schedule whose id is already stored is dropped without comparing payloads, so a
  rerun that carries a different command under the same type and key keeps the first one silently (apart from the
  `saga.command.duplicate` line). Comparing would need the stored payload decoded on the sending path.
- **Origin**: `specs/021-sender-command-identity` research R6, 2026-12-05.
- **Status**: accepted (documented in the guide's limitations).
- **Note (2026-12-05, booking-service Q2)**: booking-service sends one type and key with two payloads on purpose (a
  business rejection and a `CommandFailed` reaction; the first outcome stands). Keep "first wins, no error" (D3); a
  payload comparison may at most add a WARN or a counter, never fail the sender.

### G-021-02: An immediate keyed command is deduplicated only within one unit of work
- **Description**: an `IN_UNIT_OF_WORK` keyed command stores no message; a repeat in the same unit of work is skipped,
  but in separate units of work the handler runs each time, with the same `CommandId`, and deduplicates on it (D5).
- **Origin**: `specs/021-sender-command-identity` D5, 2026-12-05.
- **Status**: accepted (by design; documented).

### G-021-03: A key is free again after the retention sweep
- **Description**: the store keeps no key table: a key is used while its message is retained, in any status, and the
  retention sweep (`saga-forge.transport.retention`, 7 days) frees it. A policy rerun later than that stores a new
  command.
- **Origin**: `specs/021-sender-command-identity` D2, 2026-12-05.
- **Status**: accepted (documented; lengthen the retention where reruns can come later).
- **Note (2026-12-05, booking-service Q1)**: Spring Modulith republishes an incomplete publication without bound, so a
  policy can rerun after any retention. No decision change: the default stays 7 days; the guide now calls a key a
  deduplication window and tells handlers whose effect must not repeat to keep their own business check.

### G-021-04: The Kafka transport must carry the keyed identity
- **Description**: when the Kafka transport is built, it must carry a keyed command's `CommandId` (value, scope and
  the `keyed` flag) as message key or header, and deduplicate on it where it stores messages, or Property 51 does not
  hold there.
- **Origin**: `specs/021-sender-command-identity` research R14, 2026-12-05.
- **Status**: open (with the Kafka transport).

### G-021-05: A concurrent second sender waits for the first in Postgres
- **Description**: two transactions inserting the same keyed message id: the second `INSERT ... ON CONFLICT DO
  NOTHING` waits on the first's uncommitted row until it commits (then stores nothing) or rolls back (then inserts).
  The in-memory store emulates the wait. A long sender transaction therefore delays a racing one.
- **Origin**: `specs/021-sender-command-identity` research R4, 2026-12-05.
- **Status**: accepted (documented).

### G-021-06: A saga step's keyed send after a policy's is a repeat without saga scope
- **Description**: the keyed message id is the same with or without the saga scope. If a policy stores a keyed command
  first and a saga step later sends the same type and key, the step's send is dropped as a repeat; the stored command
  carries no saga, so its failure for good is set aside without compensating that saga (`CommandFailure` requires a
  saga-scoped id, and the relay reports only those). Tested in `CommandFailureCompensationTest`.
- **Origin**: `specs/021-sender-command-identity` implementation (T026), 2026-12-05.
- **Status**: accepted (documented in the guide's limitations; give a step's keyed command a key no policy uses).

## Failure policy for outbox commands (022)

### G-022-01: Hand-assembled hosts pass classifiers to the runtime and the transport separately
- **Description**: `SagaRuntime.Builder.failureClassifier(s)` and `InMemoryTransport.Builder.failureClassifier(s)` take
  their own lists, so a host that assembles both by hand can give them different classifiers, and a step and the relay
  then classify one failure differently. The starter passes one `FailureClassifiers` bean to both; the fixture shares
  one instance.
- **Origin**: `specs/022-outbox-failure-policy` research, 2026-12-05.
- **Status**: accepted (documented in the guide's limitations).

### G-022-02: `CommandFailed` carries no process metadata
- **Description**: like outcome events (019 D6), `CommandFailed` carries no `SagaMetadata`; a command sent without an
  `IdempotencyKey` can be correlated only by its type and generated id.
- **Origin**: `specs/022-outbox-failure-policy` research, 2026-12-05.
- **Status**: accepted (send with a key to correlate).

### G-022-03: No adapter for Spring Framework's `@Retryable` and `@ConcurrencyLimit`
- **Description**: Spring Framework 7's resilience annotations reject calls with their own exceptions; no classifier
  names them transient, and their retries multiply with the relay's like Resilience4j's.
- **Origin**: `specs/022-outbox-failure-policy` research R8, 2026-12-05.
- **Status**: open (list the types in `saga-forge.failures.transient-types` meanwhile).

### G-022-04: The outbox post-processor keeps only the `EventDispatcher` role
- **Description**: `ApplicationEventPublishingOutbox.wrap` keeps an `Outbox` registered also as the `EventDispatcher`
  (roles come from the bean definition's declared type, so a dual-role object declared `Outbox` stays an outbox only and
  does not become a second dispatcher); a bean registered as any other Saga Forge SPI too (a `MessageStore`, say) fails
  startup.
- **Origin**: `specs/022-outbox-failure-policy` US6, 2026-12-05.
- **Status**: accepted (two beans).

### G-022-05: A command budget's `retryOn` is set on the annotation only
- **Description**: `saga-forge.transport.commands[<type>]` overrides attempts and backoff, not `retryOn`; a type
  without an annotated budget has no `retryOn`, so its unmarked failures are `UNCLASSIFIED` (still retried to the
  budget, then `EXHAUSTED`).
- **Origin**: `specs/022-outbox-failure-policy` data model, 2026-12-05.
- **Status**: accepted (use `saga-forge.failures.transient-types`).

### G-022-06: The Kafka transport must reuse the composition and the budgets
- **Description**: when built, the Kafka transport must classify through the same `FailureClassifiers`, honour command
  budgets and announce `CommandFailed` (with G-021-04, the keyed identity), or Properties 52 and 53 do not hold there.
- **Origin**: `specs/022-outbox-failure-policy` research, 2026-12-05.
- **Status**: open (with the Kafka transport).

### G-022-07: Resilience4j's Spring Boot auto-configuration is not tested on Spring Boot 4.1
- **Description**: `Resilience4jHandlerAdviceTest` registers `resilience4j-spring6`'s aspect configuration by hand;
  whether `resilience4j-spring-boot3` starts on Boot 4.1 is Resilience4j's to answer.
- **Origin**: `specs/022-outbox-failure-policy` research R8 and T002, 2026-12-05.
- **Status**: open (revisit with a Boot 4 Resilience4j starter).

### G-022-08: The fixture and Spring test mode apply only a command's declared budget
- **Description**: `LoopBackTransport` applies `@Command(retry = ...)` and otherwise `outboxCommandAttempts`, not the
  `saga-forge.transport.commands[...]` override; its budget waits advance the `FixtureClock` where the relay sleeps
  until the due time, so timestamps differ (the parity test ignores them). Properties 52 and 53's "steps and relay
  agree" half is covered by the fixture parity tests and the shared `FailureClassifiers` instance, not by one harness
  across `saga-forge-runtime` and `saga-forge-transport-inmemory` (T061).
- **Origin**: `specs/022-outbox-failure-policy` implementation (T055 to T061), 2026-12-05.
- **Status**: accepted (documented in `saga-forge-test/README.md` and the guide's limitations).

## Message operations (023)

### G-023-01: A saga's command set aside before V8 cannot be redelivered
- **Description**: the sender reaction is stored with a set-aside only since V8 (`sender_reaction`). A saga-scoped
  command set aside earlier has none, and a redelivery is refused `SENDER_REACTION_UNKNOWN` (FR-008: refuse unless
  the reaction is known to be `IGNORED`). Most such commands made their saga compensate, so refusing is the safe side.
- **Status**: accepted; discard them. No backfill from saga state (research R2).

### G-023-02: Only the latest operator action is stored with a message
- **Description**: `operator_action`/`operator_name`/`operator_reason`/`operator_at` hold the latest write; a message
  redelivered, set aside again and then discarded keeps only the discard. Earlier actions are in the INFO log lines
  (`saga.transport.message.redelivered`/`.discarded`) and the `saga_forge.message.operations` counter.
- **Status**: deferred until someone needs a full audit table (research R5).

### G-023-03: A discarded keyed message holds its key only while retained
- **Description**: a discard keeps a keyed id from being revived by `appendIfAbsent` (the `REVIVE_CANCELLED` guard),
  but once the retention sweep removes the row the key is free again, as G-021-03.
- **Status**: accepted, as G-021-03.

### G-023-04: A Kafka transport must implement message operations
- **Description**: `MessageOperations` and the `MessageStore` operator methods are transport-agnostic; a Kafka
  transport must store the sender reaction with its dead-letter records and implement redeliver/discard by the same
  rules (`StoredMessage.redeliveryRefusal()`), or answer `NOT_SUPPORTED`.
- **Status**: open, with the Kafka transport.

### G-023-05: No message operations under Spring Modulith interop
- **Description**: under interop the messages live in Modulith's event publication registry. The starter still
  registers the transport's `MessageOperations` bean, but `ModulithMessageStore` does not implement the operator
  methods (writes would answer `NOT_SUPPORTED`), and the `sagamessages` endpoint answers 503 naming the registry
  (detected by the store's class name). Operators use Modulith's own tools.
- **Status**: accepted; revisit if Modulith interop gains adopters who need it.

### G-023-06: A redelivery on a standby instance waits for the leader's poll
- **Description**: the redelivery signals the local relay; on a standby the leader picks the message up on its next
  poll (up to `saga-forge.transport.poll-interval`), as G-013-01.
- **Status**: accepted, as G-013-01.

### G-023-07: No bulk message operations
- **Description**: one message per call; redelivering every message set aside by one outage is a loop over a listing.
- **Status**: deferred, as G-015-05.

### G-023-08: The fixture keeps only given-up commands
- **Description**: the fixture's `messages()` lists the commands it gave up on (and what became of them), not every
  message: it stores no log of handled events or commands. Its register is written outside any unit of work and is not
  a rollback participant (a give-up happens after the delivering unit of work ended), unlike `KeyedMessageIds`.
- **Status**: accepted; tasks.md T049's "rollback participant" did not apply.

## Stable message names (024)

### G-024-01: No aliases
- **Description**: a type has one name. SF-28 proposed `aliases` for reading old payload types; they cannot help
  commands, whose name is hashed into ids that SQL cannot recompute, and events can be renamed with one `UPDATE` of
  waiting and set-aside rows (guide `renaming.md`). A type that declares a name still reads rows stored under its own
  class name.
- **Status**: deferred; add `aliases` (read-only, events only) if an adopter cannot run the `UPDATE`.

### G-024-02: Renaming a step method is still a data change
- **Description**: step names are method names, stored in `saga_instance.steps`, history, outcomes and hashed into a
  step's `CommandId`. There is no `@SagaStep(name)`. Association properties, deadline names, context keys and payload
  field names are likewise stored as written.
- **Status**: deferred; documented in `renaming.md` ("Needs a migration").

### G-024-03: The scanner accepts two `@SagaStep` methods with one name
- **Description**: overloads such as `on(A)` and `on(B)` pass validation, but step names are method names, so their
  records collide. Found while writing `StableSagaNameTest`; pre-existing, not caused by 024.
- **Status**: open; candidate rule: step method names unique per saga.

### G-024-04: A named event outside the model and the scanned packages is unreadable after a restart
- **Description**: the starter's `MessageTypes` holds the model's commands and events, named commands and events in
  the scanned packages, and contributors' classes. An event with a declared name that only a listener publishes,
  declared outside those packages, is stored under its name and then cannot be resolved: it is set aside.
- **Status**: accepted; declare such types in a scanned package or through a `SagaModelContributor`.

### G-024-05: Hand-assembled hosts must pass `MessageTypes`
- **Description**: `PostgresMessageStore`'s old constructors use `MessageTypes.none()`, which resolves only class
  names; a message stored under a declared name is then set aside. `ModulithMessageStore` likewise.
- **Status**: accepted; documented in `renaming.md`. Revisit with G-022-01 (one place to hand host settings over).

### G-024-06: No startup check of stored payload types
- **Description**: a deploy that drops or renames a type without `name` is noticed per message, when it is set aside
  as unreadable, not at startup.
- **Status**: deferred; a check would query distinct waiting payload types at startup.

### G-024-07: Command budget property keys are class names
- **Description**: `saga-forge.transport.commands[<type>]` keys are checked against the model's class names; the relay
  also matches a budget by the stored name, so both work at delivery, but the starter's check knows only class names.
- **Status**: accepted.

### G-024-08: Ordering keys of events use aggregate class names
- **Description**: moving an aggregate changes the ordering key of events recorded after the deploy, so they are not
  ordered against events of the same aggregate still waiting from before.
- **Status**: accepted; documented.

### G-024-09: jMolecules command names are not read
- **Description**: `CommandId.keyed` and `ScheduledCommandId.of` are static and see only the built-in vocabulary, so
  a command's name comes from Saga Forge's `@Command(name)` only. jMolecules event names are read only with
  `saga-forge.jmolecules.event-names=true` (`JMoleculesDomainTypeResolver.withEventNames()`), off by default so an
  upgrade does not change stored payload types.
- **Status**: accepted.

### G-024-10: A new name during a rolling deploy
- **Description**: an older release cannot read a message stored under a name only the newer one declares; it sets the
  message aside. Keeping the old class name as the name avoids it; a new logical name needs two deploys.
- **Status**: accepted; documented in `renaming.md`.

### G-024-11: Kafka must carry stable names
- **Description**: a Kafka transport must use `DomainTypes.messageName` for its type header and `MessageTypes` to read.
- **Status**: open, with the Kafka transport.

### G-024-12: A compensation method's name is part of its commands' identity
- **Description**: commands a `@SagaCompensation` sends are scoped to the compensation method's name
  (`WorkContext.running(compensation.name())`), so the name is hashed into their `CommandId` and used to find the
  sender of a failed outbox command (`Sender.resolve`). Renaming the method while a compensation is in flight gives a
  re-run new ids and makes a late failure report `unknown-sender` (ignored, no `COMPENSATION_FAILED`). Instances and
  history store only the step it undoes.
- **Origin**: booking-service question 1 on D8, 2026-12-14 (they renamed `rejectAction` to `refuseRequest`).
- **Status**: documented in `renaming.md` (0.9.1). Candidate fix: scope compensation commands by `forStep`; that changes
  ids itself, so it needs a spec and an upgrade note.

### G-024-13: The fixture compared stored types with class names
- **Description**: after 024, `SagaFixture` mapped compensations by `Class.forName(storedSagaType)`, and
  `instance(Class, ...)`, `Then.expectCommandFailed` and `expectCommandDiscarded` compared stored types with
  `Class.getName()`. With a declared name that is not the class name, `expectCompensations` silently fell back to step
  names (booking-service D8) and the other lookups failed. `SagaOutcome.sagaType()` and other core Javadoc still said
  "fully qualified class name" (D7).
- **Status**: fixed for 0.9.1: the fixture resolves through `TypeNames.ofSaga`, `DomainTypes.messageName` and the new
  `SagaRuntime.sagaTypes()`; Javadoc corrected; the Spring example's `FailedOrders` compares with `TypeNames.ofSaga`.
  Regression test `NamedSagaCompensationsTest`.

## Additional associations (025)

### G-025-01: No declarative form of an added association
- **Description**: an association is added only by calling `SagaContext.associateWith` from a step; there is no
  annotation attribute (for example on `@SagaStep`) that associates the instance with an event property.
- **Origin**: `specs/025-additional-associations` research R1. The call covers values that are not event properties;
  a static form would add a scanner rule.
- **Status**: deferred; revisit if adopters repeat the same one-line call in every start step.

### G-025-02: An abandoned start keeps only its start association
- **Description**: a start whose unit of work never committed (a crash after the creation write) has only the start
  association; associations its start step would have added are not there until the start event is redelivered and
  the step runs (015 adoption). `FailAbandonedStart` writes `SagaFailed` with the start association only.
- **Origin**: spec 025 FR-011.
- **Status**: accepted.

### G-025-03: No uniqueness of an added value across instances
- **Description**: nothing stops two instances of one saga type from holding the same value for an added property; an
  event carrying it then continues both. The duplicate-start check covers only the start association.
- **Origin**: spec 025, Assumptions.
- **Status**: accepted; an application that needs one instance per value keeps that rule in its domain.

### G-025-04: A Kafka transport needs nothing for associations
- **Description**: associations are instance state in storage; no message carries them except outcome events, whose
  `associations()` a Kafka transport must serialise like any payload.
- **Origin**: spec 025 plan.
- **Status**: noted for the Kafka transport.

### G-025-05: The exhausted-on-redelivery path keeps no association
- **Description**: when a redelivery finds a step's retries already exhausted, nothing runs, so the failure write
  keeps no association that the crashed attempts added; they were never committed. The path passes an empty map by
  construction; no test forces it.
- **Origin**: spec 025 T018/T016.
- **Status**: accepted.

