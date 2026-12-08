# Tasks: Stable Message Names

- [x] T001 `name` on `@Command`, `@DomainEvent`, `@Saga`; `AnnotationMetadataTest`
- [x] T002 `TypeNames`, `DomainTypeResolver.messageName`, `SagaForgeAnnotations.commandName`, `DomainTypes.messageName` and the R30 name conflict
- [x] T003 `MessageTypes` and `MessageTypesTest`
- [x] T004 `CommandId.keyed` and the runtime's command ids hash the name; `StableCommandNameTest`
- [x] T005 Scanner rules R35, R36; `StableNameRulesTest`
- [x] T006 Runtime saga and event names; `StableSagaNameTest`
- [x] T007 Transport payload types, ordering keys, budgets; fixture
- [x] T008 Postgres `MessageTypes` constructor; `MovedCommandPostgresContainerTest`
- [x] T009 jMolecules `withEventNames()`; `JMoleculesEventNamesTest`
- [x] T010 Starter `MessageTypes` bean, `saga-forge.jmolecules.event-names`, README
- [x] T011 Guide `renaming.md`, model reference, validation rules; `.kiro` R35, R36, Property 55; memory.md G-024
- [x] T012 Whole build with container suites
