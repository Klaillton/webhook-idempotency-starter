package io.github.klaillton.starter.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.klaillton.starter.config.WebhookIdempotencyProperties.Secret;
import io.github.klaillton.starter.config.WebhookIdempotencyProperties.Source;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class WebhookIdempotencyPropertiesTest {

    private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");

    @Test
    void shouldAcceptDefaultsAndASourceWithOneActiveSecret() {
        var properties = configured("github", secret("example", null));

        assertDoesNotThrow(() -> properties.check(NOW));
        properties.setBodyLimitBytes(0);
        assertDoesNotThrow(() -> properties.check(NOW));
        properties.setBodyLimitBytes(Integer.MAX_VALUE - 1);
        assertDoesNotThrow(() -> properties.check(NOW));
    }

    @Test
    void shouldAcceptAnExpiredSecretWhenAnotherSecretIsStillActive() {
        var source = new Source();
        source.setSecrets(List.of(secret("retired", NOW.minusSeconds(1)), secret("current", NOW)));
        var properties = new WebhookIdempotencyProperties();
        properties.setSources(Map.of("github", source));

        assertDoesNotThrow(() -> properties.check(NOW));
    }

    @Test
    void shouldRejectABlankSecretAndASourceWithNoActiveSecret() {
        assertMessage(configured("github", secret("", null)), "secret must not be blank");
        assertMessage(configured("github", secret("   ", null)), "secret must not be blank");
        assertMessage(configured("github", secret(null, null)), "secret must not be blank");
        assertMessage(configured("stripe", secret("old", NOW.minusNanos(1))), "needs an active secret");

        var empty = new WebhookIdempotencyProperties();
        empty.setSources(Map.of("github", new Source()));
        assertMessage(empty, "needs an active secret");
    }

    @Test
    void shouldRejectABodyLimitOrLeaseThatTheAdapterCannotUse() {
        var properties = configured("github", secret("example", null));

        properties.setBodyLimitBytes(-1);
        assertMessage(properties, "body-limit-bytes");
        properties.setBodyLimitBytes(Integer.MAX_VALUE);
        assertMessage(properties, "body-limit-bytes");

        properties.setBodyLimitBytes(1024 * 1024);
        properties.setLease(Duration.ZERO);
        assertMessage(properties, "lease");
        properties.setLease(Duration.ofSeconds(-1));
        assertMessage(properties, "lease");
        properties.setLease(null);
        assertMessage(properties, "lease");

        properties.setLease(Duration.ofMinutes(2));
        var source = properties.getSources().get("github");
        source.setBodyLimitBytes(Integer.MAX_VALUE);
        assertMessage(properties, "sources.github.body-limit-bytes");
        source.setBodyLimitBytes(null);
        source.setLease(Duration.ZERO);
        assertMessage(properties, "sources.github.lease");
    }

    private static void assertMessage(WebhookIdempotencyProperties properties, String fragment) {
        var failure = assertThrows(IllegalStateException.class, () -> properties.check(NOW));
        assertTrue(failure.getMessage().contains(fragment), failure.getMessage());
    }

    private static WebhookIdempotencyProperties configured(String name, Secret secret) {
        var source = new Source();
        source.setSecrets(List.of(secret));
        var properties = new WebhookIdempotencyProperties();
        properties.setSources(Map.of(name, source));
        return properties;
    }

    private static Secret secret(String key, Instant expiresAt) {
        var secret = new Secret();
        secret.setKey(key);
        secret.setExpiresAt(expiresAt);
        return secret;
    }
}
