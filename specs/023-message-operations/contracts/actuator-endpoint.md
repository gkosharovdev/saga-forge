# Contract: `sagamessages` Actuator endpoint (starter)

`@Endpoint(id = "sagamessages", defaultAccess = Access.READ_ONLY)`, class `SagaMessagesEndpoint` in
`io.github.gkosharovdev.sagaforge.spring.actuator`, created by `SagaMessagesEndpointConfiguration` when Actuator is
on the class path, the endpoint is available (`@ConditionalOnAvailableEndpoint`) and a transport is configured. It
reads a `Supplier<MessageOperations>` on every request; the starter registers the transport's `MessageStoreQueries`
as the `MessageOperations` bean (backs off for an application bean). Under Modulith interop the bean exists too,
but the endpoint detects Modulith's message store and answers 503 without calling it (G-023-05); in Spring test mode the
bean is the attached fixture's `messages()`.

Access follows Boot: reads need the endpoint exposed (`management.endpoints.web.exposure.include=sagamessages`);
writes also need `management.endpoint.sagamessages.access=unrestricted`. Secure it with Spring Security.

## `GET /actuator/sagamessages`

Query parameters (all optional): `status` (repeatable; default `SET_ASIDE`), `kind` (`EVENT`|`COMMAND`),
`payloadType`, `sagaType` + `sagaId` (both or neither), `orderingKey`, `limit` (1–500, default 50), `cursor`.

200:
```json
{ "messages": [ {
    "messageId": "…", "kind": "COMMAND", "payloadType": "com.acme.SendReceiptCommand", "orderingKey": "…",
    "status": "SET_ASIDE", "attempts": 5, "recordedAt": "…", "setAsideAt": "…", "setAsideReason": "MAX_ATTEMPTS",
    "lastFailure": { "type": "…", "message": "…", "at": "…" },
    "sourceSaga": { "type": "…", "id": "…" }, "sagaId": "…", "senderReaction": "IGNORED",
    "operatorAction": { "action": "REDELIVERED", "operator": "alice", "reason": "…", "at": "…" } } ],
  "next": "bTE6NDI" }
```
Absent values are `null`. 400 for a bad parameter (unknown status, limit out of range, bad cursor, half a saga pair).

## `GET /actuator/sagamessages/{messageId}`

200: the message as above plus `"payload"` (the decoded payload as JSON, or the stored text if unreadable). 404 if
unknown.

## `POST /actuator/sagamessages/{messageId}/{action}` with `{"reason": "…"}`

`action` ∈ `redeliver`, `discard`. The operator is the authenticated principal's name.

| Case | Status | Body |
|---|---|---|
| no principal | 401 | `{"error": "a message operation needs an authenticated principal"}` |
| unknown action, blank or too long reason | 400 | `{"error": "…"}` |
| `Applied` | 200 | `{"result": "APPLIED", "message": {…}}` |
| `NotApplied(NOT_FOUND)` | 404 | `{"result": "NOT_APPLIED", "reason": "NOT_FOUND"}` |
| other `NotApplied` | 409 | `{"result": "NOT_APPLIED", "reason": "SENDER_REACTED", "status": "SET_ASIDE", "sagaId": "…"}` |
| writes not enabled | Boot's answer (endpoint read-only) | — |

## No `MessageOperations` (Modulith interop, or no transport)

Every operation answers 503 `{"error": "message operations are not available: the messages live in Spring
Modulith's event publication registry; use its tools"}` (or "…no Saga Forge transport is configured").

## Unchanged

`sagaforge` (read-only status, counts, leadership, schema) and `sagas`. No new Saga Forge property.
`ReadmePropertiesTest` is unaffected; the starter README documents the endpoint.
