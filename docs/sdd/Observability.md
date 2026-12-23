# Observability

v0.1 observability requirements for the webhook starter. This file replaces the adopt placeholder. The readiness probe below is already served by the sample app. The starter emits the five counters into the application's Micrometer registry. An application without a registry still serves the request and records nothing.

## Requirements

- The sample application exposes readiness at `GET /actuator/health`. HTTP 200 with status `UP` means the process can receive webhooks, including its database check. The probe path is not `/health`.
- The starter does not embed its own health endpoint. An application that wants the same probe brings Spring Boot Actuator.
- v0.1 adds five Micrometer counters. A request may increment `received` and one outcome counter. Tags are limited to `source`. A counter must not use the idempotency key, the signature, the body, or the fingerprint as a tag.
- The `source` tag is the configured source name. A name that is not configured, including a path segment chosen by the client, is `unknown`.
- `webhook.idempotency.received` increments once for each `POST /webhooks/{source}` the controller handles, including rejections.
- `webhook.idempotency.replays` increments when a completed delivery is replayed.
- `webhook.idempotency.in_progress` increments on HTTP 409.
- `webhook.idempotency.fingerprint_mismatch` increments on HTTP 422.
- `webhook.idempotency.signature_failure` increments on HTTP 401 for a bad signature, a missing signature, an unknown source, or a timestamp outside tolerance.
- HTTP 400 and HTTP 413 have no counter of their own in v0.1. The cleanup job emits no metric in v0.1.
- The starter does not log secret values, signature headers, raw bodies, or stored response bodies. v0.1 does not add a correlation-id access log.
