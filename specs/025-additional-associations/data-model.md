# Data Model: Additional Saga Associations (025)

No new stored entity and no schema change. The existing association map holds more than one entry.

## Association (existing, widened)

| Field | Rule |
|---|---|
| property | non-blank `String`, stored as written (`saga_association.association_property`); a stored name, like step method names |
| value | non-blank `String` |

- One value per property per instance (primary key `(saga_id, association_property)`).
- The start association comes from the start event at the creation write. Added associations come from steps.
- Never removed; deleted with the instance.

## SagaInstance (core SPI, additive)

- New wither `SagaInstance withAssociations(Map<String, String> associations)`: a copy with the given map (validated
  like the constructor: non-null, non-empty, unmodifiable copy). Used only by the runtime's lifecycle.
- No new field.

## Lifecycle working copy (runtime, package-private)

`EngineSagaLifecycle` gains:

| Member | Behaviour |
|---|---|
| `void associate(String property, String value)` | requires a loaded, active working copy; same value → no-op; other value → `IllegalStateException` naming the saga type, instance, property, current and requested value; otherwise replaces the working copy with the added association and records it in `addedAssociations` |
| `Map<String, String> associations()` | the working copy's current associations (live) |
| `Map<String, String> addedAssociations()` | unmodifiable copy, insertion order, of what this unit of work added |
| `void keepAssociations(Map<String, String> added)` | for the status writes after a failure: adds each absent property; an equal value is a no-op; a different value is skipped and reported to `Diagnostics.associationNotKept` |

Outcome events built by `complete`, `fail`, `endCompensated`, `endCompensationFailed` read `workingCopy.associations()`,
so they carry every association without change.

## Per-attempt result (runtime, package-private)

`RunSteps.Failed(String step, Throwable cause, Correlation correlation, int attempt, Map<String, String>
addedAssociations)`: the associations the failed attempt added, empty when none.

## State transitions

Unchanged. `associate` is allowed while the instance is `CREATED` (the start unit of work) or `RUNNING`, inside a step's
unit of work. A `@StartCompensation` step associates before the runtime records the compensation start, which keeps the
association (it is in the same unit of work's working copy).
