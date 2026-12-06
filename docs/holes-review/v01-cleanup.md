# Holes review: cleanup of expired completed rows

ADR-0004 filled `expires_at` and left deletion of those rows for later. This slice adds the batch job. The intake still replays a completed row that the job has not removed yet.

## Ambiguities

- One store call deletes at most 100 completed rows. One scheduler wake repeats that call until a call returns fewer than 100. Each call is its own statement. The wake is every hour. The batch size and the interval are not configurable per source.
- Flyway V3 adds a non-unique partial index on `expires_at` for rows whose `status` is `COMPLETED`. In-progress rows are outside that index.
- `expires_at` equal to the cleanup clock is kept. Only an expiry strictly before that clock is eligible. A null `expires_at` is kept.
- A row locked by an open transaction is skipped (`FOR UPDATE SKIP LOCKED`) and can be deleted by a later batch.
- The intake does not delete on read. `shouldKeepTheRowWhenTheRecordTtlHasPassed` still replays a completed row whose seven days have passed, until the job removes it.

## Contradictions

- ADR-0004 says the cleanup job stays deferred in that decision. This slice adds the job. The ADR text is unchanged.
- Earlier holes reviews say a past `expires_at` still replays and nothing deletes the row. That remains true for a row the job has not removed. After the job deletes it, the next delivery runs the handler again.

## Missing AC

- Per-source TTL is still the seven-day default. The job does not read a per-source setting.
- The job does not delete an in-progress row, including one whose lease has already ended. Takeover still owns that case.
- The separate `e2e/` module, `ci/images.lock.yaml`, and openapi-diff stay out. `gauntlet.config.json` is not edited. Gherkin is unchanged because no scenario described deletion.
- The scheduler always starts. A property such as `webhook.idempotency.cleanup.enabled` is not in this slice.

## Unhappy/edge

- A completed row with `expires_at` already before the clock is deleted. The same key then runs the handler again and stores a new completed row.
- A completed row whose `expires_at` is exactly the clock is not deleted. The retry still replays and does not run the handler.
- An in-progress row with a lease still in the future and `expires_at` in the past stays. The retry is HTTP 409.
- An in-progress row whose lease has ended and whose `expires_at` is past stays. The cleanup does not remove it.
- Three expired completed rows and a limit of two delete two rows. The next store call deletes the one that remains.
- One job wake whose first batch is full and whose second batch is short deletes both. A wake whose first batch is already short does not ask for another.
