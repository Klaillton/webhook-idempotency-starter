# Holes review: timestamp outside tolerance

Stripe signatures carry a timestamp. The scenario "a Stripe delivery outside the timestamp tolerance is rejected" starts from a valid Stripe signature and then sets the signed timestamp older than the tolerance. The MAC is valid for that timestamp. The failure is the age. The response is HTTP 401.

## Ambiguities

- GitHub signatures have no timestamp. The scenario uses Stripe. The sample tolerance is 5 minutes. The step reads that configured duration and places the timestamp one second outside it.
- The tolerance comparison is inclusive. A timestamp exactly at the tolerance still verifies. That boundary stays in the core unit test. This scenario does not cover it.
- The Stripe event id is present, so a missing key is not the reason for the 401.

## Contradictions

- ADR-0004 does not discuss timestamp tolerance. OpenAPI 401 already says the signature or the timestamp check failed. This scenario does not change the contract.
- The bad-signature, oversized-body, missing-key, and in-progress scenarios were already in the feature. This review records the step behind the merged timestamp sentences.

## Missing AC

- A timestamp exactly at the tolerance has no Gherkin scenario.
- Nonce storage is still not product behavior.
- Per-source tolerance overrides are not in this scenario. The step uses the application tolerance.

## Unhappy/edge

- A Stripe delivery whose signed timestamp is older than the tolerance returns HTTP 401 and stores nothing. The handler does not run.
