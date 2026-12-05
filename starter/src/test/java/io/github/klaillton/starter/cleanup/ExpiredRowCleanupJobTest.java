package io.github.klaillton.starter.cleanup;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.klaillton.core.intake.ExpiredRowCleanup;
import io.github.klaillton.core.intake.IdempotencyRecord;
import io.github.klaillton.core.intake.IdempotencyStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ExpiredRowCleanupJobTest {

    private static final Instant START = Instant.parse("2026-06-01T12:00:00Z");

    @Test
    void shouldRepeatWhileABatchIsFullAndStopWhenOneIsShort() {
        var store = new ScriptedStore(ExpiredRowCleanup.BATCH, ExpiredRowCleanup.BATCH, 40);
        var clock = new SequenceClock(START);
        var job = new ExpiredRowCleanupJob(store, clock);

        assertEquals(ExpiredRowCleanup.BATCH * 2 + 40, job.deleteOneBatch());
        assertEquals(List.of(START, START.plusSeconds(1), START.plusSeconds(2)), store.instants);
        assertEquals(ExpiredRowCleanup.BATCH, store.limits.get(0));
        assertEquals(ExpiredRowCleanup.BATCH, store.limits.get(1));
        assertEquals(ExpiredRowCleanup.BATCH, store.limits.get(2));
    }

    @Test
    void shouldStopWhenTheFirstBatchIsAlreadyShort() {
        var store = new ScriptedStore(0);
        var job = new ExpiredRowCleanupJob(store, Clock.fixed(START, ZoneOffset.UTC));

        assertEquals(0, job.deleteOneBatch());
        assertEquals(List.of(START), store.instants);
    }

    private static final class SequenceClock extends Clock {

        private Instant next;

        private SequenceClock(Instant start) {
            this.next = start;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            var current = next;
            next = next.plusSeconds(1);
            return current;
        }
    }

    private static final class ScriptedStore implements IdempotencyStore {

        private final int[] counts;
        private int index;
        private final List<Instant> instants = new ArrayList<>();
        private final List<Integer> limits = new ArrayList<>();

        private ScriptedStore(int... counts) {
            this.counts = counts;
        }

        @Override
        public int deleteExpiredCompleted(Instant now, int limit) {
            if (index >= counts.length) {
                throw new AssertionError("cleanup asked for another batch after a short one");
            }
            instants.add(now);
            limits.add(limit);
            return counts[index++];
        }

        @Override
        public Optional<IdempotencyRecord> find(String source, String key) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean insertInProgress(
                String source, String key, String fingerprint, Instant lockedUntil, Instant createdAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean clearStoredBody(String source, String key) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean takeover(
                String source, String key, String fingerprint, Instant expectedLockedUntil, Instant newLockedUntil) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean complete(String source, String key, Instant expectedLockedUntil, byte[] responseBody) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean deleteInProgress(String source, String key, Instant expectedLockedUntil) {
            throw new UnsupportedOperationException();
        }
    }
}
