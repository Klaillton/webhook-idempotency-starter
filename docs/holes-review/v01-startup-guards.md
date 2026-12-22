# Holes review: malformed Stripe timestamps, startup config, and parse-after-signature

Three v0.1 guards from the 2026-12-10 audit. None of them change the HTTP contract. A Stripe timestamp that does not fit in an instant is a failed signature (HTTP 401). Configuration that cannot be used fails at startup. The Stripe event id is read only after the signature verifies, and the parser stops at 32 nested containers.

## Ambiguities

- `±Long.MAX_VALUE` is the timestamp text `t=9223372036854775807` and `t=-9223372036854775807`. `Long.MIN_VALUE` is a different value and is not this case.
- `ArithmeticException` is caught next to `DateTimeException`. A timestamp that `Instant` accepts does not overflow `Duration` for the instants Java can represent. The catch is there so a future overflow still fails the signature instead of becoming HTTP 500.
- "Active secret" uses `SigningSecret.activeAt`: a null expiry is active, and an expiry equal to the startup clock is active. A blank key is rejected even when another secret on that source is active.
- Nesting is counted on values inside the top-level object. The top-level `{` itself does not count. Thirty-two nested arrays or objects still yield a later top-level `id`. Thirty-three do not, so the id is missing and the response is HTTP 400.
- The sample app reads `GITHUB_WEBHOOK_SECRET` and `STRIPE_WEBHOOK_SECRET` with no default. Tests supply those properties. A real run without them does not start.

## Contradictions

- OpenAPI already maps a failed signature or timestamp check to 401, and a missing key to 400. These guards do not add a status.
- The 409 lease path and the README wording are unchanged. This review does not decide them.
- GitHub still takes its key from `X-GitHub-Delivery` before the signature check. That header is not parsed as JSON. Only Stripe was parsing the body first.

## Missing AC

- There is still no `lock_timeout`, and the Postgres path still does not surface 409 for a live lease.
- The five Micrometer counters named in the SDD are still not emitted.
- A generic source still has no signature scheme and still answers 401.
- Deduplicating GitHub by body hash stays out of v0.1.

## Unhappy/edge

- A Stripe header `t=±Long.MAX_VALUE` returns HTTP 401, stores nothing, and does not run the handler.
- A body of 100 000 nested arrays and no valid signature returns HTTP 401. The event id is not parsed.
- A signed Stripe body nested past 32 containers returns HTTP 400, because the id is not read. It does not return HTTP 500.
- Startup fails when the body limit is negative or `Integer.MAX_VALUE`, when the lease is missing or not positive, when a secret is blank, or when a configured source has no active secret.
