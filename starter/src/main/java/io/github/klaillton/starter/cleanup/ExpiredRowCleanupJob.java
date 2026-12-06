package io.github.klaillton.starter.cleanup;

import io.github.klaillton.core.intake.ExpiredRowCleanup;
import io.github.klaillton.core.intake.IdempotencyStore;
import java.time.Clock;
import java.util.Objects;

/**
 * Retention cleanup. The intake does not call this.
 * One wake repeats a batch until a batch deletes fewer than {@link ExpiredRowCleanup#BATCH} rows.
 * This method does not open a transaction around the loop, so each store call stays a short statement.
 */
public final class ExpiredRowCleanupJob {

    private final IdempotencyStore store;
    private final Clock clock;

    public ExpiredRowCleanupJob(IdempotencyStore store, Clock clock) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public int deleteOneBatch() {
        var deleted = 0;
        int batch;
        do {
            batch = store.deleteExpiredCompleted(clock.instant(), ExpiredRowCleanup.BATCH);
            deleted += batch;
        } while (batch == ExpiredRowCleanup.BATCH);
        return deleted;
    }
}
