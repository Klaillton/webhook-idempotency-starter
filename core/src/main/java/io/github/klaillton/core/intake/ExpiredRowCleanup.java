package io.github.klaillton.core.intake;

import java.time.Instant;
import java.util.Objects;

/**
 * Which stored rows a cleanup batch may remove. The intake does not call this.
 * A completed row that is still present is replayed even when its expiry is past.
 */
public final class ExpiredRowCleanup {

    /** Rows one store call may delete. A cleanup wake repeats the call until one returns fewer. */
    public static final int BATCH = 100;

    private ExpiredRowCleanup() {}

    /**
     * A completed row whose expiry is strictly before {@code now}.
     * An in-progress row stays, whether or not its lease is still valid.
     * A null expiry stays. An expiry equal to {@code now} stays.
     */
    public static boolean eligible(IdempotencyRecord.Status status, Instant expiresAt, Instant now) {
        if (status != IdempotencyRecord.Status.COMPLETED) {
            return false;
        }
        if (expiresAt == null) {
            return false;
        }
        return expiresAt.isBefore(now);
    }

    public static void requireArguments(Instant now, int limit) {
        Objects.requireNonNull(now, "now");
        if (limit < 1) {
            throw new IllegalArgumentException("limit");
        }
    }
}
