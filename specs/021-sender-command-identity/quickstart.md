# Quickstart: validating sender-supplied command identity (021)

How to prove the feature end to end once it is built. Contracts: [gateway-and-identity.md](contracts/gateway-and-identity.md),
[message-store-append-if-absent.md](contracts/message-store-append-if-absent.md),
[fixture-and-spring-test.md](contracts/fixture-and-spring-test.md).

## Prerequisites

- JDK 21 (CI also runs 25), Maven, Docker for the container suites.
- Branch `021-sender-command-identity`, built once: `mvn -q -DskipTests install`.

## Baseline

Before any 021 change (T001, 2026-12-05), `mvn -pl saga-forge-core,saga-forge-runtime,saga-forge-transport-inmemory
clean test` passed: core 626 tests, runtime 923 (1 skipped), in-memory transport 128. A non-clean run can fail with
"Unresolved compilation problem" when an IDE's compiler left classes in `target/`; build with `clean`.

## 1. The identity (core, no infrastructure)

```bash
mvn -pl saga-forge-core test -Dtest='IdempotencyKeyTest,KeyedCommandIdTest'
```

Expect: key validation cases, the golden values of `CommandId.keyed`, `("a/b","c")` ≠ `("a","b/c")`, `inStep` keeps the
value, unkeyed factories unchanged.

## 2. The runtime's gateway (in-memory doubles)

```bash
mvn -pl saga-forge-runtime -am test -Dsurefire.failIfNoSpecifiedTests=false -Dtest='KeyedCommandGatewayTest'
```

Expect: keyed send outside and inside a saga step (in-step identity, ordinal counted), D5 skip within one unit of work,
`reschedule` in the batch and through the outbox, errors roll the unit of work back.

## 3. The store contract and Property 51 (in-memory transport)

```bash
mvn -pl saga-forge-transport-inmemory -am test -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest='InMemoryMessageStoreTest,KeyedCommandProperty51Test,KeyedCommandTransportTest'
```

Expect: contract cases A1 to A9 and R1 to R6 green; a policy run three times stores one message and its handler runs
once (SC-001); a keyed command scheduled three times and rescheduled once runs once at the new time (SC-002); the
handler sees one `CommandId` value across a relay retry (SC-003); `saga_forge.command.duplicates` counts 2.

## 4. Postgres (container suite)

```bash
mvn -Pcontainer-tests -pl saga-forge-storage-postgres -am verify -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest='PostgresMessageStoreContainerTest'
```

Expect: the same contract cases, with A6/A7 on two real connections; no schema change (the `SchemaSnapshotTest` and the
frozen migration checksums are unchanged).

## 5. Fixture and Spring test mode

```bash
mvn -pl saga-forge-test,saga-forge-spring-boot-test,saga-forge-example-spring -am test \
  -Dsurefire.failIfNoSpecifiedTests=false -Dtest='KeyedCommandFixtureTest,KeyedPolicyContextTest'
```

Expect: fixture cases F1 to F7 and Spring cases S1, S2.

## 6. Whole build

```bash
mvn spotless:apply
```

```bash
mvn -Pcontainer-tests verify
```

```bash
mvn -P release -Dgpg.skip -DskipTests install
```

Expect: every existing test passes with its expected identities unchanged (SC-005), Javadoc builds, and
`docs/guide/build-llms-full.sh` leaves `llms-full.txt` unchanged after the guide recipe is written.

## Manual check (SC-004)

Read the guide recipe "Sending a command from a policy" and the example policy: no business-key deduplication code, no
"already done for this due date" check, and the effect still happens once under redelivery.
