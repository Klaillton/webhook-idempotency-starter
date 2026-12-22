package io.github.klaillton.core.intake;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Body limit, then signature, then the idempotency row.
 * Checks stop before the store when the body or the signature fails.
 * A Stripe event id is read from the body only after the signature verifies.
 */
public final class WebhookIntake {

    private static final int SETTLE_ATTEMPTS = 3;

    private final IdempotencyStore store;
    private final Clock clock;

    public WebhookIntake(IdempotencyStore store, Clock clock) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public IntakeDecision receive(IntakeCommand command, WebhookHandler handler) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(handler, "handler");
        if (BodyLimit.exceeds(command.body(), command.bodyLimitBytes())) {
            return new IntakeDecision.Rejected(IntakeDecision.Reason.BODY_TOO_LARGE);
        }
        if (!signatureOk(command)) {
            return new IntakeDecision.Rejected(IntakeDecision.Reason.SIGNATURE);
        }
        var keyed = withStripeEventId(command);
        if (keyed.key() == null || keyed.key().isBlank()) {
            return new IntakeDecision.MissingKey();
        }
        var fingerprint = Fingerprint.sha256Hex(keyed.body());
        for (var attempt = 0; attempt < SETTLE_ATTEMPTS; attempt++) {
            var decision = settle(keyed, handler, fingerprint);
            if (decision != null) {
                return decision;
            }
        }
        throw new IllegalStateException("idempotency store did not settle");
    }

    private static IntakeCommand withStripeEventId(IntakeCommand command) {
        if (command.scheme() != SignatureScheme.STRIPE) {
            return command;
        }
        var eventId = StripeEventId.topLevel(command.body()).orElse(null);
        return new IntakeCommand(
                command.source(),
                eventId,
                command.body(),
                command.bodyLimitBytes(),
                command.scheme(),
                command.signatureHeader(),
                command.secrets(),
                command.timestampTolerance(),
                command.lease());
    }

    private boolean signatureOk(IntakeCommand command) {
        var now = clock.instant();
        return switch (command.scheme()) {
            case GITHUB -> GithubSignature.verifies(command.body(), command.signatureHeader(), command.secrets(), now);
            case STRIPE ->
                StripeSignature.verifies(
                        command.body(),
                        command.signatureHeader(),
                        command.secrets(),
                        command.timestampTolerance(),
                        now);
        };
    }

    private IntakeDecision settle(IntakeCommand command, WebhookHandler handler, String fingerprint) {
        var existing = store.find(command.source(), command.key());
        if (existing.isEmpty()) {
            var lockedUntil = clock.instant().plus(command.lease());
            if (!store.insertInProgress(command.source(), command.key(), fingerprint, lockedUntil, clock.instant())) {
                return null;
            }
            return runHandler(command, handler, fingerprint, lockedUntil);
        }
        return decideExisting(command, handler, fingerprint, existing.get());
    }

    private IntakeDecision decideExisting(
            IntakeCommand command, WebhookHandler handler, String fingerprint, IdempotencyRecord existing) {
        if (existing.status() == IdempotencyRecord.Status.COMPLETED) {
            if (existing.fingerprint().equals(fingerprint)) {
                return replay(existing);
            }
            return new IntakeDecision.Rejected(IntakeDecision.Reason.FINGERPRINT);
        }
        if (clock.instant().isBefore(existing.lockedUntil())) {
            return new IntakeDecision.InProgress(wholeSecondsUntil(clock.instant(), existing.lockedUntil()));
        }
        var newLock = clock.instant().plus(command.lease());
        if (!store.takeover(command.source(), command.key(), fingerprint, existing.lockedUntil(), newLock)) {
            return null;
        }
        return runHandler(command, handler, fingerprint, newLock);
    }

    private IntakeDecision runHandler(
            IntakeCommand command, WebhookHandler handler, String fingerprint, Instant lockedUntil) {
        byte[] produced;
        try {
            var event = new WebhookEvent(command.source(), command.key(), command.body(), fingerprint);
            produced = Objects.requireNonNull(handler.handle(event), "handler result").body();
        } catch (RuntimeException ex) {
            store.deleteInProgress(command.source(), command.key(), lockedUntil);
            throw ex;
        }
        var stored = ResponseRetention.bodyToStore(produced);
        if (!store.complete(command.source(), command.key(), lockedUntil, stored)) {
            throw new IllegalStateException("in-progress delivery disappeared before completion");
        }
        return new IntakeDecision.Completed(produced, false);
    }

    private IntakeDecision replay(IdempotencyRecord existing) {
        var now = clock.instant();
        var stored = existing.responseBody();
        if (ResponseRetention.shouldClearStoredBody(existing.createdAt(), stored, now)) {
            store.clearStoredBody(existing.source(), existing.key());
        }
        return new IntakeDecision.Completed(ResponseRetention.replayBody(existing.createdAt(), stored, now), true);
    }

    /**
     * Partial seconds round up so the caller waits until the lease has ended.
     * An exact whole number of seconds is unchanged.
     */
    static long wholeSecondsUntil(Instant now, Instant lockedUntil) {
        var remaining = Duration.between(now, lockedUntil);
        if (remaining.isZero() || remaining.isNegative()) {
            return 0;
        }
        var seconds = remaining.toSeconds();
        if (remaining.getNano() > 0) {
            seconds++;
        }
        return seconds;
    }
}
