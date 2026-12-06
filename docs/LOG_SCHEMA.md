# LogGuard log event schema v1

All timestamps are UTC RFC 3339 values. The ingestion idempotency key is the pair
`(site_id, event_id)`. Labels used to evaluate injected faults are deliberately not
part of this schema.

## Event

| Field | Type | Required | Constraint |
|---|---|---:|---|
| `event_id` | UUID string | yes | Stable across retries |
| `occurred_at` | timestamp | yes | UTC, not more than 5 minutes in the future |
| `method` | string | yes | `GET`, `POST`, `PUT`, `PATCH`, `DELETE`, `HEAD`, `OPTIONS` |
| `path` | string | yes | Starts with `/`; query string removed; max 2048 chars |
| `status` | integer | yes | 100–599 |
| `duration_ms` | number | yes | 0–3,600,000 |
| `bytes_sent` | integer | no | Non-negative |
| `client_ip_hash` | string | no | SHA-256 hex; raw IP is forbidden |
| `user_agent` | string | no | Redacted and capped at 512 chars |
| `request_id` | string | no | Max 128 chars |
| `upstream` | string | no | Logical service name, not a credential-bearing URL |

Unknown fields are rejected. `authorization`, `cookie`, token/password-like values,
and raw query strings are forbidden at both collector and server boundaries.

## Normalized event example

```json
{"event_id":"9cfb7258-f04b-4db5-8581-fd95ab4dd342","occurred_at":"2026-11-30T13:30:00.123Z","method":"GET","path":"/api/products","status":200,"duration_ms":17.4,"bytes_sent":842,"client_ip_hash":"2bb80d537b1da3e38bd30361aa855686bde0ba2e9a7166fef6a25fe97bf527a","user_agent":"Mozilla/5.0","request_id":"req-01","upstream":"shop"}
```

The bundled Nginx line is a transport format: it emits `duration_seconds`, which the
collector converts to the contract field `duration_ms` before transmission. It derives
`event_id` from the request ID. In production, the edge must generate a cryptographically
random request ID when one is absent.

