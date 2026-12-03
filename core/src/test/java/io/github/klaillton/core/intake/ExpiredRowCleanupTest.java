package io.github.klaillton.core.intake;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ExpiredRowCleanupTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");

    @Test
    void shouldSelectOnlyACompletedRowWhoseExpiryIsBeforeNow() {
        var past = NOW.minusNanos(1);

        assertTrue(ExpiredRowCleanup.eligible(IdempotencyRecord.Status.COMPLETED, past, NOW));
        assertFalse(ExpiredRowCleanup.eligible(IdempotencyRecord.Status.COMPLETED, NOW, NOW));
        assertFalse(ExpiredRowCleanup.eligible(IdempotencyRecord.Status.COMPLETED, NOW.plusNanos(1), NOW));
        assertFalse(ExpiredRowCleanup.eligible(IdempotencyRecord.Status.COMPLETED, null, NOW));
        assertFalse(ExpiredRowCleanup.eligible(IdempotencyRecord.Status.IN_PROGRESS, past, NOW));
    }

    @Test
    void shouldRejectAMissingClockOrANonPositiveLimit() {
        assertThrows(NullPointerException.class, () -> ExpiredRowCleanup.requireArguments(null, 1));
        assertThrows(IllegalArgumentException.class, () -> ExpiredRowCleanup.requireArguments(NOW, 0));
        assertThrows(IllegalArgumentException.class, () -> ExpiredRowCleanup.requireArguments(NOW, -1));
        ExpiredRowCleanup.requireArguments(NOW, 1);
    }
}
