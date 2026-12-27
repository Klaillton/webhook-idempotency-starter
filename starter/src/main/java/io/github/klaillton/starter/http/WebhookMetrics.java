package io.github.klaillton.starter.http;

import io.github.klaillton.core.intake.IntakeDecision;
import io.github.klaillton.starter.config.WebhookIdempotencyProperties;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Five counters from the observability SDD. The only tag is the configured
 * source name. A path segment that is not configured is {@code unknown}.
 */
public final class WebhookMetrics {

    static final String RECEIVED = "webhook.idempotency.received";
    static final String REPLAYS = "webhook.idempotency.replays";
    static final String IN_PROGRESS = "webhook.idempotency.in_progress";
    static final String FINGERPRINT_MISMATCH = "webhook.idempotency.fingerprint_mismatch";
    static final String SIGNATURE_FAILURE = "webhook.idempotency.signature_failure";
    static final String UNKNOWN_SOURCE = "unknown";

    private static final String SOURCE = "source";

    private final MeterRegistry registry;

    public WebhookMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    void received(String sourceTag) {
        increment(RECEIVED, sourceTag);
    }

    void signatureFailure(String sourceTag) {
        increment(SIGNATURE_FAILURE, sourceTag);
    }

    void outcome(IntakeDecision decision, String sourceTag) {
        switch (decision) {
            case IntakeDecision.Completed completed when completed.replay() -> increment(REPLAYS, sourceTag);
            case IntakeDecision.Completed ignored -> {
                // The first completion is counted only on received.
            }
            case IntakeDecision.InProgress ignored -> increment(IN_PROGRESS, sourceTag);
            case IntakeDecision.Rejected rejected when rejected.reason() == IntakeDecision.Reason.FINGERPRINT ->
                    increment(FINGERPRINT_MISMATCH, sourceTag);
            case IntakeDecision.Rejected rejected when rejected.reason() == IntakeDecision.Reason.SIGNATURE ->
                    increment(SIGNATURE_FAILURE, sourceTag);
            case IntakeDecision.Rejected ignored -> {
                // HTTP 413 has no outcome counter.
            }
            case IntakeDecision.MissingKey ignored -> {
                // HTTP 400 has no outcome counter.
            }
        }
    }

    String sourceTag(String source, WebhookIdempotencyProperties properties) {
        var sources = properties.getSources();
        if (sources == null || source == null || !sources.containsKey(source)) {
            return UNKNOWN_SOURCE;
        }
        return source;
    }

    private void increment(String name, String sourceTag) {
        if (registry == null) {
            return;
        }
        registry.counter(name, SOURCE, sourceTag).increment();
    }
}
