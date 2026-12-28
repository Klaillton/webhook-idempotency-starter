# Holes review: application effect table

The sample application records its business write with `JdbcTemplate` in `webhook_effect`. The starter's `idempotency_record` table is unchanged. HTTP statuses stay as they are.

## Ambiguities

- `UNIQUE (source, key)` is the application's constraint. It is not a second primary key on the starter table. The columns are the intake source and the intake key: `X-GitHub-Delivery` for GitHub, the event `id` for Stripe.
- The migration is `V4__create_webhook_effect.sql` in the sample-app module. Flyway applies it on the same database after the starter's V1–V3, because both sets sit on `classpath:db/migration`. The script is not inside the starter jar.
- The insert runs inside the intake transaction, before a forced handler failure. A throw rolls the effect row back with the idempotency row. A replay does not insert again.
- The starter's own Postgres tests still create `handler_effect` in the test. That table is not this migration.

## Contradictions

- OpenAPI and Gherkin are unchanged. The effect table is not an HTTP field.
- ADR-0005 still stands. A new GitHub delivery id is a new key, so it inserts a new effect row. This table does not deduplicate by body.

## Missing AC

- There is no `ON CONFLICT` clause. A second insert of the same source and key fails the statement.
- The cleanup job does not delete `webhook_effect`. The sample app removes its rows only in the test reset.

## Unhappy/edge

- A handler failure leaves zero effect rows. The following delivery of the same key stores one.
- A replay of a completed delivery leaves that one row in place.
- A rejected signature, a missing key, and a body over the limit leave zero effect rows.
