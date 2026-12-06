# Quickstart: validating Message Operations

**Feature**: [spec.md](spec.md) | Contracts: [contracts/](contracts/)

## Prerequisites

JDK 21+, Maven, Docker for the container runs.

Baseline: `mvn -B verify -o` on `master` before 023, 2,346 tests green (container suites not included).

## 1. Unit and contract runs (no database)

```bash
mvn -pl saga-forge-core,saga-forge-runtime,saga-forge-transport-inmemory,saga-forge-test -am verify
```

Expect green:
- `MessageStoreContract` operator cases on `InMemoryMessageStore` ([message-store-spi.md](contracts/message-store-spi.md)).
- Runtime tests: each path of [command-failure-reaction.md](contracts/command-failure-reaction.md) passes its reaction.
- `TransportAcceptanceSuite`: a set-aside command, fixed and redelivered, is handled once without waiting for a poll
  (SC-002); a discarded one is never delivered across a restart (SC-004).
- `OutboxCommandFailureParityTest`: fixture and relay refuse the same redeliveries.

## 2. Postgres runs

```bash
mvn -Pcontainer-tests -pl saga-forge-storage-postgres -am verify
```

Expect: contract cases on `PostgresMessageStore`; two connections redelivering one message → one `APPLIED`; a keyed
append with a discarded id is skipped; `SchemaSnapshotTest` matches `schema-levels/V8.json`; V1→V8 migration and
`schema-upgrade-023.sql` both produce the V8 schema.

## 3. Starter and Spring example

```bash
mvn -Pcontainer-tests -pl saga-forge-spring-boot-starter,saga-forge-example-spring -am verify
```

Expect the endpoint cases of [actuator-endpoint.md](contracts/actuator-endpoint.md): default read-only (write refused),
401 without a principal, 400 without a reason, 404/409 answers, 503 under Modulith interop. The Spring example's
container test walks the acceptance path below.

## 4. Manual walk-through (Spring example)

1. Make `SendReceiptCommand`'s handler fail until its budget is used; it is set aside.
2. `GET /actuator/sagamessages` → the command, `setAsideReason` `MAX_ATTEMPTS`, `senderReaction` `ANNOUNCED`.
3. Fix the handler; with `management.endpoint.sagamessages.access=unrestricted` and a signed-in user,
   `POST /actuator/sagamessages/{id}/redeliver` `{"reason":"receipt service restored"}` → 200 `APPLIED`; the handler
   runs once; `GET /actuator/sagamessages?status=CONSUMED` shows `operatorAction` with the user.
4. Set another one aside and `POST …/discard` → 200; `status=CANCELLED`; the set-aside count and `ATTENTION` health
   clear; it never runs after a restart.
5. A saga-scoped command whose saga compensated: `POST …/redeliver` → 409 `SENDER_REACTED` with the `sagaId`.

## 5. Whole build

```bash
mvn -Pcontainer-tests verify
```

```bash
mvn -P release -Dgpg.skip -DskipTests install
```

Then `docs/guide/build-llms-full.sh` and check `llms-full.txt` is unchanged after a second run (SC-006).
