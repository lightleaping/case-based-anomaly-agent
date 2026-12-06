# LogGuard HTTP API contract v1

Base path: `/api/v1`. JSON is UTF-8. Error bodies use
`{"code":"machine_code","message":"safe explanation"}`.

## Ingest a batch

`POST /api/v1/ingest/batches`

Headers: `Authorization: Bearer <ingest-key>`, `Content-Type: application/json`.
The key is displayed once and only a salted SHA-256 hash is stored.

```json
{
  "batch_id": "4b33b16f-11eb-48e6-933c-0b2042b46532",
  "collector_id": "shop-nginx-01",
  "collector_version": "0.1.0",
  "events": [{
    "event_id": "9cfb7258-f04b-4db5-8581-fd95ab4dd342",
    "occurred_at": "2026-11-30T13:30:00.123Z",
    "method": "GET",
    "path": "/api/products",
    "status": 200,
    "duration_ms": 17.4
  }]
}
```

Limits: 500 events and 2 MiB per request. The response is successful when every valid
event has been committed; retries with the same events are safe.

```json
{"batch_id":"4b33b16f-11eb-48e6-933c-0b2042b46532","accepted":1,"duplicates":0,"rejected":0}
```

## Read overview

`GET /api/v1/overview?minutes=60` returns bucketed request/error counts and latency.

## Incidents

`GET /api/v1/incidents` returns at most 200 incidents ordered by opening time. Optional
`status` values are `open`, `investigating`, `resolved`, and `closed`.

`GET /api/v1/incidents/{id}` returns incident metadata and its ordered detection signals.
Every signal includes detector key/version, observed value, threshold, severity, reason,
and bucket time. It also returns investigation notes and status history.

`PATCH /api/v1/incidents/{id}/status` accepts `status`, `changed_by`, and optional
`false_positive`. Allowed transitions are validated by the server:
`open → investigating|closed`, `investigating → open|resolved`,
`resolved → investigating|closed`, and `closed → investigating`.

`POST /api/v1/incidents/{id}/notes` accepts an author and a non-empty note up to 4,000
characters. Notes are append-only.

## Log search

`GET /api/v1/logs` supports `from`, `to`, exact `status`, path prefix, minimum duration,
exact request ID, and server pagination. Page size is capped at 200 and a query may span
at most seven days. Results never include request bodies, raw client IPs, cookies, or tokens.

## Health

`GET /actuator/health` is unauthenticated and contains no secret values.

