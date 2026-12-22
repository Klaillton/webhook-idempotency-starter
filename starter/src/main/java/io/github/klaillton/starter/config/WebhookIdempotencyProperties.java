package io.github.klaillton.starter.config;

import io.github.klaillton.core.intake.BodyLimit;
import io.github.klaillton.core.intake.SigningSecret;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Adapter defaults the application can override. Lease and timestamp tolerance
 * are not architecture locks; the body limit default is the contract's 1 MiB.
 */
@ConfigurationProperties(prefix = "webhook.idempotency")
public class WebhookIdempotencyProperties {

    private int bodyLimitBytes = BodyLimit.DEFAULT_BYTES;
    private Duration lease = Duration.ofMinutes(2);
    private Duration timestampTolerance = Duration.ofMinutes(5);
    private Map<String, Source> sources = new LinkedHashMap<>();

    public int getBodyLimitBytes() {
        return bodyLimitBytes;
    }

    public void setBodyLimitBytes(int bodyLimitBytes) {
        this.bodyLimitBytes = bodyLimitBytes;
    }

    public Duration getLease() {
        return lease;
    }

    public void setLease(Duration lease) {
        this.lease = lease;
    }

    public Duration getTimestampTolerance() {
        return timestampTolerance;
    }

    public void setTimestampTolerance(Duration timestampTolerance) {
        this.timestampTolerance = timestampTolerance;
    }

    public Map<String, Source> getSources() {
        return sources;
    }

    public void setSources(Map<String, Source> sources) {
        this.sources = sources;
    }

    /**
     * Fails startup when a limit, a lease, or a source secret cannot be used.
     * The body limit stays at most {@code Integer.MAX_VALUE - 1} because the
     * adapter reads one byte past the limit.
     */
    public void check(Instant now) {
        if (now == null) {
            throw new IllegalStateException("webhook.idempotency clock is required");
        }
        checkBodyLimit(bodyLimitBytes, "webhook.idempotency.body-limit-bytes");
        checkLease(lease, "webhook.idempotency.lease");
        if (sources == null) {
            return;
        }
        for (var entry : sources.entrySet()) {
            checkSource(entry.getKey(), entry.getValue(), now);
        }
    }

    private static void checkSource(String name, Source source, Instant now) {
        var path = "webhook.idempotency.sources." + name;
        if (source == null) {
            throw new IllegalStateException(path + " is missing");
        }
        if (source.getBodyLimitBytes() != null) {
            checkBodyLimit(source.getBodyLimitBytes(), path + ".body-limit-bytes");
        }
        if (source.getLease() != null) {
            checkLease(source.getLease(), path + ".lease");
        }
        var secrets = source.getSecrets();
        if (secrets == null || secrets.isEmpty()) {
            throw new IllegalStateException(path + " needs an active secret");
        }
        var active = 0;
        for (var secret : secrets) {
            if (secret == null || secret.getKey() == null || secret.getKey().isBlank()) {
                throw new IllegalStateException(path + " secret must not be blank");
            }
            var signing = new SigningSecret(secret.getKey().getBytes(StandardCharsets.UTF_8), secret.getExpiresAt());
            if (signing.activeAt(now)) {
                active++;
            }
        }
        if (active == 0) {
            throw new IllegalStateException(path + " needs an active secret");
        }
    }

    private static void checkBodyLimit(int limit, String name) {
        if (limit < 0 || limit > Integer.MAX_VALUE - 1) {
            throw new IllegalStateException(name + " must be from 0 through " + (Integer.MAX_VALUE - 1));
        }
    }

    private static void checkLease(Duration lease, String name) {
        if (lease == null || lease.isZero() || lease.isNegative()) {
            throw new IllegalStateException(name + " must be positive");
        }
    }

    public static class Source {

        private Integer bodyLimitBytes;
        private Duration lease;
        private Duration timestampTolerance;
        private List<Secret> secrets = new ArrayList<>();

        public Integer getBodyLimitBytes() {
            return bodyLimitBytes;
        }

        public void setBodyLimitBytes(Integer bodyLimitBytes) {
            this.bodyLimitBytes = bodyLimitBytes;
        }

        public Duration getLease() {
            return lease;
        }

        public void setLease(Duration lease) {
            this.lease = lease;
        }

        public Duration getTimestampTolerance() {
            return timestampTolerance;
        }

        public void setTimestampTolerance(Duration timestampTolerance) {
            this.timestampTolerance = timestampTolerance;
        }

        public List<Secret> getSecrets() {
            return secrets;
        }

        public void setSecrets(List<Secret> secrets) {
            this.secrets = secrets;
        }
    }

    public static final class Secret {

        private String key = "";
        private Instant expiresAt;

        public String getKey() {
            return key;
        }

        public void setKey(String key) {
            this.key = key;
        }

        public Instant getExpiresAt() {
            return expiresAt;
        }

        public void setExpiresAt(Instant expiresAt) {
            this.expiresAt = expiresAt;
        }

        @Override
        public String toString() {
            var present = key != null && !key.isEmpty();
            return "Secret[present=" + present + ", expiresAt=" + expiresAt + "]";
        }
    }
}
