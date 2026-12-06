# Contract: `MessageOperations` (core, public API)

Package `io.github.gkosharovdev.sagaforge.core.operations`. Implemented by the in-memory transport's
`MessageStoreQueries` (`InMemoryTransport.queries()`) and the fixture (`SagaFixture.messages()`). Thread-safe.

```java
public interface MessageOperations {
  MessagePage list(MessageListing listing);
  Optional<StoredMessage> find(String messageId);              // with payload
  MessageOperationResult redeliver(String messageId, OperatorRequest request);
  MessageOperationResult discard(String messageId, OperatorRequest request);
}
```

## `list`

- Returns messages matching `listing`, in append (position) order, at most `listing.limit()`, without payloads, after
  `listing.cursor()` if given. `next` is present iff the page is full.
- Statuses default to `SET_ASIDE`. Each message carries `setAsideAt`, `senderReaction`, `operatorAction`.
- Paging returns each message at most once even if statuses change between calls (keyset on position, FR-003); a
  message that changed status may be absent from later pages.
- `IllegalArgumentException` for a null listing.

## `find`

- The message with its payload. An unreadable payload is returned as the stored JSON text (`payload` is a `String`);
  `Optional.empty()` for an unknown id. Blank id → `IllegalArgumentException`.

## `redeliver`

Preconditions: non-blank `messageId`, non-null `request`.

| Stored state | Result | Effect |
|---|---|---|
| unknown id | `NotApplied(NOT_FOUND)` | none |
| status ≠ `SET_ASIDE` | `NotApplied(WRONG_STATUS, status)` | none |
| saga-scoped command, reaction `SENDER_REACTED` | `NotApplied(SENDER_REACTED, SET_ASIDE, sagaId)` | none |
| saga-scoped command, reaction null/`UNKNOWN` | `NotApplied(SENDER_REACTION_UNKNOWN, SET_ASIDE, sagaId)` | none |
| store does not support it | `NotApplied(NOT_SUPPORTED)` | none |
| otherwise | `Applied(message)` | `UNCONSUMED`, attempts 0, due now, last failure kept, `operatorAction = REDELIVERED` |

After `Applied`, the transport signals its relay. Exactly one of concurrent writes on one message applies.

## `discard`

| Stored state | Result | Effect |
|---|---|---|
| unknown id | `NotApplied(NOT_FOUND)` | none |
| status ≠ `SET_ASIDE` | `NotApplied(WRONG_STATUS, status)` | none |
| store does not support it | `NotApplied(NOT_SUPPORTED)` | none |
| otherwise | `Applied(message)` | `CANCELLED`, `consumedAt = now`, `operatorAction = DISCARDED`; never delivered; no report to any saga; no `CommandFailed` |

## Side effects of an applied write (transport)

- One INFO log line: `saga.transport.message.redelivered` or `saga.transport.message.discarded` with `message=`,
  `payloadType=`, `kind=`, `orderingKey=`, `operator=`, `reason=` (and `sagaId=` when saga-scoped).
- A refused write: DEBUG `saga.transport.message.operation.refused` with `action=`, `message=`, `result=`.
- Counter `saga_forge.message.operations` +1 with `saga_forge.message.action` (`redeliver`|`discard`) and
  `saga_forge.message.result` (`applied`|`not_found`|`wrong_status`|`sender_reacted`|`sender_reaction_unknown`|
  `not_supported`).

## Compatibility

`MessageStoreQueries.redeliver(String)` stays, deprecated: it records no operator and does not check the sender's
reaction (as before 023). `find(MessageQuery)` and `status()` are unchanged.
