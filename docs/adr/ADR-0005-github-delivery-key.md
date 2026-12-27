# ADR-0005: GitHub idempotency key is an unauthenticated header

## Status

Accepted — 2026-12-27

## Context

Audit finding 1 of 2026-12-10: for source `github`, the idempotency key is the `X-GitHub-Delivery` header. GitHub's HMAC (`X-Hub-Signature-256`) covers the raw body and does not cover that header. The same signed body sent with another delivery id runs the handler again.

A redelivery from GitHub repeats `X-GitHub-Delivery`, so deduplication by that key covers a legitimate retry. Two different events can still share the same bytes. Deduplicating those bytes would collapse them into one delivery.

On 2026-12-10 Dante accepted documenting this limit for v0.1 and not deduplicating by body. The README states the same limit. Stripe is outside this finding: its key is the top-level `id` inside the signed body, and a different id fails the signature.

## Decision

- For source `github`, the idempotency key remains `X-GitHub-Delivery`. The starter does not authenticate that header.
- v0.1 does not also deduplicate a GitHub delivery by raw body or by fingerprint.
- A legitimate redelivery, which repeats the delivery id, stays one delivery and replays.
- Two GitHub events with the same body and different delivery ids stay two deliveries.
- v0.1 adds no body-dedup flag and does not change OpenAPI or Gherkin for this limit.
- Mitigation is the application's. The handler can require an identifier that sits inside the signed body, and the business effect can be idempotent on that identifier. The starter does not extract that identifier in v0.1.

## Consequences

- A caller who already has a signed body can send it again with a new `X-GitHub-Delivery`, and the handler runs again.
- Legitimate GitHub retries that keep the delivery id still replay.
- Distinct events that share the same bytes are not collapsed.
- The README is the operator-facing statement of this limit. A change to the rule needs a new ADR.

## Discarded

- Secondary deduplication by `(source, fingerprint)` inside the retention window. Identical bodies from different events would become one delivery.
- A `dedupe-by-body` flag, including a default of true for GitHub. That is the same collapse, behind a switch v0.1 does not offer.
- Using `Idempotency-Key` as the GitHub key. GitHub's own id is `X-GitHub-Delivery`.
- Treating `X-GitHub-Delivery` as signed. The provider signature covers the body, and the starter does not invent a signature for the header.
