package io.github.klaillton.core.intake;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class MemoryIdempotencyStoreTest {

    private static final Instant UNTIL = Instant.parse("2026-01-01T00:00:00Z");

    private final MemoryIdempotencyStore store = new MemoryIdempotencyStore();

    @Test
    void shouldRejectInsertWhenTheKeyAlreadyExists() {
        assertTrue(store.insertInProgress("github", "delivery-1001", "fp", UNTIL, UNTIL));

        assertFalse(store.insertInProgress("github", "delivery-1001", "other", UNTIL.plusSeconds(1), UNTIL));

        assertEquals("fp", store.find("github", "delivery-1001").orElseThrow().fingerprint());
        assertEquals(UNTIL, store.find("github", "delivery-1001").orElseThrow().lockedUntil());
        assertEquals(UNTIL, store.find("github", "delivery-1001").orElseThrow().createdAt());
    }

    @Test
    void shouldRejectTakeoverWhenTheRowIsMissingCompletedOrTheLeaseDiffers() {
        var next = UNTIL.plusSeconds(30);
        assertFalse(store.takeover("github", "missing", "next", UNTIL, next));

        assertTrue(store.insertInProgress("github", "delivery-1001", "fp", UNTIL, UNTIL));
        assertFalse(store.takeover("github", "delivery-1001", "next", UNTIL.plusSeconds(1), next));
        assertEquals("fp", store.find("github", "delivery-1001").orElseThrow().fingerprint());

        assertTrue(store.complete("github", "delivery-1001", UNTIL, new byte[] {1}));
        assertFalse(store.takeover("github", "delivery-1001", "next", UNTIL, next));
        assertEquals(IdempotencyRecord.Status.COMPLETED, store.find("github", "delivery-1001").orElseThrow().status());
    }

    @Test
    void shouldReportWhetherDeleteRemovedTheInProgressRow() {
        assertFalse(store.deleteInProgress("github", "delivery-1001", UNTIL));

        assertTrue(store.insertInProgress("github", "delivery-1001", "fp", UNTIL, UNTIL));
        assertFalse(store.deleteInProgress("github", "delivery-1001", UNTIL.plusSeconds(1)));
        assertTrue(store.find("github", "delivery-1001").isPresent());

        assertTrue(store.deleteInProgress("github", "delivery-1001", UNTIL));
        assertTrue(store.find("github", "delivery-1001").isEmpty());
        assertFalse(store.deleteInProgress("github", "delivery-1001", UNTIL));
    }

    @Test
    void shouldRejectCompleteWhenThisAttemptNoLongerOwnsTheRow() {
        assertFalse(store.complete("github", "delivery-1001", UNTIL, new byte[] {1}));

        assertTrue(store.insertInProgress("github", "delivery-1001", "fp", UNTIL, UNTIL));
        assertFalse(store.complete("github", "delivery-1001", UNTIL.plusSeconds(1), new byte[] {1}));
        assertEquals(IdempotencyRecord.Status.IN_PROGRESS, store.find("github", "delivery-1001").orElseThrow().status());
    }

    @Test
    void shouldClearStoredBodyOnlyWhenTheCompletedRowHasOne() {
        assertFalse(store.clearStoredBody("github", "delivery-1001"));

        assertTrue(store.insertInProgress("github", "delivery-1001", "fp", UNTIL, UNTIL));
        assertFalse(store.clearStoredBody("github", "delivery-1001"));

        assertTrue(store.complete("github", "delivery-1001", UNTIL, new byte[] {1}));
        assertTrue(store.clearStoredBody("github", "delivery-1001"));
        assertNull(store.find("github", "delivery-1001").orElseThrow().responseBody());
        assertEquals(IdempotencyRecord.Status.COMPLETED, store.find("github", "delivery-1001").orElseThrow().status());
        assertFalse(store.clearStoredBody("github", "delivery-1001"));
    }

    @Test
    void shouldDeleteOnlyExpiredCompletedRowsAndOnlyUpToTheLimit() {
        var now = UNTIL.plus(ResponseRetention.RECORD).plusSeconds(1);
        var expiringNow = now.minus(ResponseRetention.RECORD);
        complete("github", "old-completed", UNTIL);
        complete("stripe", "old-completed-too", UNTIL);
        complete("github", "exact", expiringNow);
        complete("github", "fresh", now);
        assertTrue(store.insertInProgress("github", "leased", "fp", now.plusSeconds(30), UNTIL));

        assertEquals(1, store.deleteExpiredCompleted(now, 1));
        assertEquals(1, expiredStillPresent());
        assertEquals(1, store.deleteExpiredCompleted(now, 1));
        assertTrue(store.find("github", "old-completed").isEmpty());
        assertTrue(store.find("stripe", "old-completed-too").isEmpty());
        assertEquals(IdempotencyRecord.Status.COMPLETED, store.find("github", "exact").orElseThrow().status());
        assertEquals(IdempotencyRecord.Status.COMPLETED, store.find("github", "fresh").orElseThrow().status());
        assertEquals(IdempotencyRecord.Status.IN_PROGRESS, store.find("github", "leased").orElseThrow().status());
        assertEquals(0, store.deleteExpiredCompleted(now, 10));
    }

    @Test
    void shouldKeepAnInProgressRowWhoseLeaseAlreadyEnded() {
        var now = UNTIL.plus(ResponseRetention.RECORD).plusSeconds(1);
        assertTrue(store.insertInProgress("github", "delivery-1001", "fp", UNTIL, UNTIL));

        assertEquals(0, store.deleteExpiredCompleted(now, 10));

        var row = store.find("github", "delivery-1001").orElseThrow();
        assertEquals(IdempotencyRecord.Status.IN_PROGRESS, row.status());
        assertEquals(UNTIL, row.lockedUntil());
    }

    @Test
    void shouldRejectCleanupWhenTheClockOrTheLimitIsUnusable() {
        assertThrows(NullPointerException.class, () -> store.deleteExpiredCompleted(null, 1));
        assertThrows(IllegalArgumentException.class, () -> store.deleteExpiredCompleted(UNTIL, 0));
        assertEquals(0, store.deleteExpiredCompleted(UNTIL, 1));
    }

    private void complete(String source, String key, Instant createdAt) {
        assertTrue(store.insertInProgress(source, key, "fp", createdAt.plusSeconds(30), createdAt));
        assertTrue(store.complete(source, key, createdAt.plusSeconds(30), new byte[] {1}));
    }

    private int expiredStillPresent() {
        var present = 0;
        if (store.find("github", "old-completed").isPresent()) {
            present++;
        }
        if (store.find("stripe", "old-completed-too").isPresent()) {
            present++;
        }
        return present;
    }
}
