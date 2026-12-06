# Security and redaction baseline

- Allow-list fields from `LOG_SCHEMA.md`; reject all unknown fields.
- Remove the complete query string before persistence. Paths are never decoded and
  reassembled from untrusted input.
- Never ingest `Authorization`, `Cookie`, `Set-Cookie`, raw client IP, request body,
  password, session, API key, JWT, or access/refresh token values.
- Hash client IP at the collector with a deployment-specific salt; never send raw IP.
- Store only a salted SHA-256 ingest-key hash and compare hashes in constant time.
- Cap batch count, request bytes, and every string length before database work.
- Log rejection reasons without echoing rejected values.
- Treat generative-AI inputs as untrusted data and send only redacted allow-listed
  evidence. Evidence IDs must be checked against the incident before saving output.

