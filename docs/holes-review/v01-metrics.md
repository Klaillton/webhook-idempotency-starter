# Holes review: five Micrometer counters

The starter emits the five counters named in `docs/sdd/Observability.md`. HTTP statuses stay as they are. The only tag is `source`.

## Ambiguities

- `source=unknown` means the path segment is not a key in `webhook.idempotency.sources`. A configured name is used even when that source has no signature scheme and the response is HTTP 401. `github` or `stripe` missing from the map is still `unknown`, so a client-controlled path never becomes a tag.
- A request increments `received` and at most one outcome counter. The first completion, HTTP 400, and HTTP 413 increment only `received`.
- The starter does not create a registry. With no `MeterRegistry` bean the request still completes and nothing is counted. The dependency is `micrometer-core` from the Spring Boot BOM, with no version in the pom.
- The cleanup job still emits no metric.

## Contradictions

- OpenAPI statuses are unchanged. The counters follow those statuses and do not add a response field.
- HTTP 401 for an unknown or unconfigured source increments `signature_failure`, which the SDD already names, including when no signature bytes were checked.

## Missing AC

- A handler exception rolls the transaction back. That request has already incremented `received` and gets no outcome counter.
- There is still no counter for the cleanup job, and no log of the secret, the signature, the body, or the fingerprint.

## Unhappy/edge

- `POST /webhooks/not-a-source` returns HTTP 401, increments `received` and `signature_failure`, and tags `source=unknown`. It does not create a counter tagged with the path segment.
- A configured source with a bad signature tags that configured name and increments `signature_failure`.
- A replay increments `replays` and no second outcome. The outcome is recorded from the intake decision before the response bytes are written, so a failure while writing the body still counts. A body over the limit increments only `received`.
