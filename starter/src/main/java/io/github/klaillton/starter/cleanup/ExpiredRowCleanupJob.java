package io.github.klaillton.starter.cleanup;

import io.github.klaillton.core.intake.ExpiredRowCleanup;
import io.github.klaillton.core.intake.IdempotencyStore;
import java.time.Clock;
import java.util.Objects;

/** One batch of the retention cleanup. The intake does not call this. */
public final class ExpiredRowCleanupJob {

    private final IdempotencyStore store;
    private final Clock clock;

    public ExpiredRowCleanupJob(IdempotencyStore store, Clock clock) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public int deleteOneBatch() {
        return store.deleteExpiredCompleted(clock.instant(), ExpiredRowCleanup.BATCH);
    }
}
