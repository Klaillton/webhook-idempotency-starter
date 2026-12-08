# Security

v0.1 security requirements for the webhook starter. `openapi/openapi.yaml` and ADR-0004 are the contract. This file replaces the adopt placeholder.

## Requirements

- Verify the provider HMAC before any idempotency write. GitHub uses `X-Hub-Signature-256`. Stripe uses `Stripe-Signature`, and the signed payload is the timestamp, a dot, and the raw body.
- A missing signature, a signature that does not match an unexpired secret, or a Stripe timestamp outside the configured tolerance is HTTP 401. The store is not written and the handler does not run. The tolerance comparison is inclusive: a timestamp exactly at the tolerance still verifies.
- An unknown source has no signature scheme. The adapter answers HTTP 401 and does not invent a header or a scheme.
- A signing secret whose expiry is already past does not verify. Any other secret in that source's list may match. Real deployments load secrets from the environment. The starter does not log secret values, signature headers, raw bodies, or stored response bodies.
- Reject a raw body over the source limit with HTTP 413 before the signature check. The default limit is 1 MiB. Nothing is stored.
- After a valid signature, a missing idempotency key is HTTP 400. Nothing is stored and the handler does not run. HTTP 401 stays reserved for the signature check. HTTP 422 stays reserved for a fingerprint mismatch.
- The store key is `(source, key)`. `tenant_id` is present and unused in v0.1.
- A different raw body for a completed key is HTTP 422 and leaves the stored result unchanged.
- An in-progress row with a valid lease is HTTP 409 with `Retry-After` in whole seconds. The cleanup job does not delete an in-progress row, whether or not the lease has ended.
- The handler runs in the application transaction. A handler failure rolls the reservation and the handler's writes back together.
- A handler result above 64 KB is returned once and stored as NULL. A stored body older than 24 hours is cleared on replay. The completed row stays until `expires_at` is before the cleanup clock.
- Core domain code does not import Spring, JDBC, the servlet API, or the starter.
- Admin routes are outside the current OpenAPI contract.
