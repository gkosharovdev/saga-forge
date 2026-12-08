# Implementation Plan: Stable Message Names

**Branch**: `024-stable-message-names` | **Spec**: [spec.md](spec.md) | **Research**: [research.md](research.md)

## Summary
Add `name` to `@Command`, `@DomainEvent` and `@Saga`; route every stored or hashed type value through one naming
function; read stored payload types through a registry.

## Constitution Check
- **I (zero-dependency core)**: `TypeNames`, `MessageTypes` and the `DomainTypeResolver.messageName` default live in
  core with no dependency.
- **II (annotation-driven)**: the name is an annotation attribute.
- **III (formal spec)**: R35, R36, the R30 extension and Property 55 in `.kiro/specs/saga-forge-framework/design.md`.
- **IV (narrow scope)**: no aliases, no step names, no schema change.
- **V (docs)**: guide page `renaming.md`, model reference, validation rules, starter README.

## Design
- Core `spi.model`: `DomainTypeResolver.messageName(Class)` (default empty; events), `DomainTypes.messageName`/
  `declaredMessageName` (commands only from `SagaForgeAnnotations.commandName`), `TypeNames.ofSaga`/`violation`,
  `MessageTypes` (`of`, `none`, `duplicates`, `resolve`, `named`). Familiar shape: a type registry, as Jackson's
  `@JsonTypeName` or Axon's `@Revision`/serializer names.
- `CommandId.keyed`, `CommandIds`, `BoundUnitOfWork`, `UnitOfWork` hash `messageName`.
- Runtime `SagaModel`, `EventSubscriptions`: `TypeNames.ofSaga`; `RunSteps`: event name in the trigger.
- Transport `LogAppender`, `OrderingKeys`, `CommandRetryBudgets`, `Relay`; fixture `LoopBackTransport`,
  `SetAsideCommands`.
- Postgres `PostgresMessageStore(DataSource, TransactionBoundary, ClassLoader, MessageTypes)`, `PayloadCodec.decode`.
- jMolecules `JMoleculesDomainTypeResolver.withEventNames()`.
- Starter: `MessageTypes` bean from `SagaModelCollector.collectMessageTypes()`, `saga-forge.jmolecules.event-names`.

## Composition over inheritance
No new class hierarchy.
