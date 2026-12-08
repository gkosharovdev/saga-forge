# Research: Stable Message Names

## D1: Default is the class name
Keeps every stored value and hashed id of an unchanged application identical, so 0.9.0 needs no migration. Proven by
`StableCommandNameTest` against the pre-024 formula.

## D2: No aliases
An alias could map an old payload type to a class for reading, but a command's name is hashed into `CommandId` and
`ScheduledCommandId`, which neither an alias nor SQL can recompute (key parts are not stored, G-ADOPT-20). The fix for a
move is to keep the old class name as `name`. Events can be renamed with one `UPDATE`. Deferred as G-024-01.

## D3: A named type reserves its own class name
`MessageTypes.resolve` falls back to `Class.forName`, so a type that starts declaring a name still reads rows stored
under its class name. R36 therefore forbids another type from declaring that class name as its name, which would
otherwise hijack those rows.

## D4: Commands are named by Saga Forge's annotation only
`CommandId.keyed(type, key)` and `ScheduledCommandId.of(type, key)` are static and called from application code with no
`DomainTypes` at hand; they read `DomainTypes.builtIn()`. If another vocabulary could name a command, the runtime and the
static factories would disagree. Outbox commands already need `@Command(delivery = OUTBOX)`, so this costs nothing.

## D5: jMolecules event names are opt-in
jMolecules' `@DomainEvent` has `namespace` and `name`. Reading them by default would change the stored payload type of
every such event on upgrade (unreadable by a rolling older release). `saga-forge.jmolecules.event-names=true` opts in;
the stable name is `namespace.name`, or `name` alone.

## D6: Sagas get `name`
`saga_type` keys every instance query, association lookup and `source_saga_type`; a moved saga without it would orphan
running instances. `@Saga(name)` follows the same rules (R35, R36 among sagas).

## D7: Unreadable, not fatal
A payload type nothing resolves is reported per message (the relay sets it aside), as an unreadable payload already
was. A startup check is G-024-06.
