package io.github.klaillton.starter;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.klaillton.core.intake.BodyLimit;
import io.github.klaillton.core.intake.ExpiredRowCleanup;
import io.github.klaillton.core.intake.Fingerprint;
import io.github.klaillton.core.intake.IdempotencyStore;
import io.github.klaillton.core.intake.ResponseRetention;
import io.github.klaillton.starter.cleanup.ExpiredRowCleanupJob;
import io.github.klaillton.starter.support.IntakeFixtures;
import io.github.klaillton.starter.support.IntakeFixtures.EffectHandler;
import io.github.klaillton.starter.support.IntakeTestApplication;
import io.github.klaillton.starter.support.Signatures;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(classes = IntakeTestApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT)
@Testcontainers
class WebhookHttpPostgresTest {

    private static final byte[] PUSH = "{\"event\":\"push\"}".getBytes(StandardCharsets.UTF_8);
    private static final byte[] OTHER = "{\"event\":\"other\"}".getBytes(StandardCharsets.UTF_8);
    private static final byte[] STRIPE_EVENT = "{\"id\":\"evt_1001\"}".getBytes(StandardCharsets.UTF_8);

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void secrets(DynamicPropertyRegistry registry) {
        registry.add("webhook.idempotency.lease", () -> "2m");
        registry.add("webhook.idempotency.timestamp-tolerance", () -> "5m");
        registry.add("webhook.idempotency.sources.github.secrets[0].key", () -> IntakeFixtures.EXPIRED_SECRET);
        registry.add("webhook.idempotency.sources.github.secrets[0].expires-at", () -> "2020-01-01T00:00:00Z");
        registry.add("webhook.idempotency.sources.github.secrets[1].key", () -> IntakeFixtures.GITHUB_SECRET);
        registry.add("webhook.idempotency.sources.stripe.secrets[0].key", () -> IntakeFixtures.STRIPE_SECRET);
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private EffectHandler handler;

    @Autowired
    private ExpiredRowCleanupJob cleanup;

    @Autowired
    private IdempotencyStore store;

    @org.springframework.boot.test.web.server.LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeEach
    void clean() {
        jdbc.execute("CREATE TABLE IF NOT EXISTS handler_effect (id text PRIMARY KEY)");
        jdbc.update("DELETE FROM handler_effect");
        jdbc.update("DELETE FROM idempotency_record");
        handler.reset();
    }

    @Test
    void shouldReturnHandlerResultWhenSignatureIsValid() throws Exception {
        var response = postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET);

        assertEquals(200, response.statusCode());
        assertArrayEquals(IntakeFixtures.ACCEPTED, response.body());
        assertEquals(1, handler.calls());
        assertEquals("COMPLETED", statusOf("delivery-1001"));
        assertArrayEquals(IntakeFixtures.ACCEPTED, storedBody("delivery-1001"));
    }

    @Test
    void shouldLeaveTenantIdNullAndOutOfThePrimaryKey() throws Exception {
        assertEquals(200, postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET).statusCode());

        assertNull(jdbc.queryForObject(
                "SELECT tenant_id FROM idempotency_record WHERE key = ?", String.class, "delivery-1001"));
        assertEquals("YES", columnFact("is_nullable"));
        assertEquals("text", columnFact("data_type"));
        assertNull(columnFact("column_default"));
        assertEquals(List.of("source", "key"), primaryKeyColumns());
    }

    @Test
    void shouldReplayStoredResultWhenDeliveryIsRepeated() throws Exception {
        assertEquals(200, postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET).statusCode());

        var replay = postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET);

        assertEquals(200, replay.statusCode());
        assertArrayEquals(IntakeFixtures.ACCEPTED, replay.body());
        assertEquals(1, handler.calls());
        assertEquals(1, effectCount());
    }

    @Test
    void shouldRejectWhenSignatureDoesNotMatch() throws Exception {
        var response = postGithub("delivery-1001", PUSH, "other-secret");

        assertEquals(401, response.statusCode());
        assertEquals(0, countRows());
        assertEquals(0, handler.calls());
    }

    @Test
    void shouldRejectWhenGithubSecretIsExpired() throws Exception {
        var response = postGithub("delivery-1001", PUSH, IntakeFixtures.EXPIRED_SECRET);

        assertEquals(401, response.statusCode());
        assertEquals(0, countRows());
    }

    @Test
    void shouldRejectWhenTheIdempotencyKeyIsMissing() throws Exception {
        var response = post("github", null, PUSH, "X-Hub-Signature-256", github(PUSH, IntakeFixtures.GITHUB_SECRET));

        assertEquals(400, response.statusCode());
        assertEquals(0, countRows());
        assertEquals(0, handler.calls());
    }

    @Test
    void shouldRejectWhenFingerprintDiffers() throws Exception {
        assertEquals(200, postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET).statusCode());
        var stored = storedBody("delivery-1001");

        var response = postGithub("delivery-1001", OTHER, IntakeFixtures.GITHUB_SECRET);

        assertEquals(422, response.statusCode());
        assertArrayEquals(stored, storedBody("delivery-1001"));
        assertEquals(1, handler.calls());
    }

    @Test
    void shouldReturnRetryAfterWhenLeaseIsValid() throws Exception {
        seed("delivery-1001", IntakeFixtures.FIXED.plusMillis(90_500), Fingerprint.sha256Hex(PUSH));

        var response = postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET);

        assertEquals(409, response.statusCode());
        assertEquals("91", response.headers().firstValue("retry-after").orElseThrow());
        assertEquals(0, handler.calls());
        assertEquals("IN_PROGRESS", statusOf("delivery-1001"));
    }

    @Test
    void shouldRejectWhenBodyExceedsLimit() throws Exception {
        var body = new byte[BodyLimit.DEFAULT_BYTES + 1];
        var response = post("github", "delivery-1001", body, "X-Hub-Signature-256", github(body, IntakeFixtures.GITHUB_SECRET));

        assertEquals(413, response.statusCode());
        assertEquals(0, countRows());
    }

    @Test
    void shouldTakeOverWhenLeaseIsExpired() throws Exception {
        seed("delivery-1001", IntakeFixtures.FIXED.minusSeconds(30), "0".repeat(64));

        var response = postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET);

        assertEquals(200, response.statusCode());
        assertEquals(1, handler.calls());
        assertEquals("COMPLETED", statusOf("delivery-1001"));
        assertEquals(Fingerprint.sha256Hex(PUSH), fingerprintOf("delivery-1001"));
    }

    @Test
    void shouldReprocessWhenTheSameDeliveryFollowsAHandlerFailure() throws Exception {
        handler.failNext();

        var failed = postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET);

        assertFalse(failed.statusCode() >= 200 && failed.statusCode() < 300);
        assertEquals(0, countRows());
        assertEquals(0, effectCount());
        assertEquals(1, handler.calls());

        var accepted = postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET);

        assertEquals(200, accepted.statusCode());
        assertArrayEquals(IntakeFixtures.ACCEPTED, accepted.body());
        assertEquals("COMPLETED", statusOf("delivery-1001"));
        assertEquals(1, effectCount());
        assertEquals(2, handler.calls());
    }

    @Test
    void shouldRunHandlerOnceWhenDeliveriesOverlap() throws Exception {
        handler.blockUntilReleased();
        var first = CompletableFuture.supplyAsync(() -> postGithubUnchecked("delivery-overlap", PUSH));
        try {
            assertTrue(handler.awaitEntered());
            var second = CompletableFuture.supplyAsync(() -> postGithubUnchecked("delivery-overlap", PUSH));
            Thread.sleep(300);
            assertEquals(1, handler.calls());
            handler.release();

            var left = first.get(20, TimeUnit.SECONDS);
            var right = second.get(20, TimeUnit.SECONDS);

            assertEquals(200, left.statusCode());
            assertEquals(200, right.statusCode());
            assertArrayEquals(IntakeFixtures.ACCEPTED, left.body());
            assertArrayEquals(right.body(), left.body());
            assertEquals(1, handler.calls());
            assertEquals(1, effectCount());
        } finally {
            handler.release();
        }
    }

    @Test
    void shouldAcceptWhenStripeSignatureMatches() throws Exception {
        var timestamp = IntakeFixtures.FIXED.getEpochSecond();
        var signature = Signatures.stripe(IntakeFixtures.STRIPE_SECRET, STRIPE_EVENT, timestamp);

        var response = post("stripe", null, STRIPE_EVENT, "Stripe-Signature", signature);

        assertEquals(200, response.statusCode());
        assertArrayEquals(IntakeFixtures.ACCEPTED, response.body());
        assertEquals("COMPLETED", statusOf("evt_1001"));
    }

    @Test
    void shouldRejectStripeWhenTheTimestampDoesNotFitInAnInstant() throws Exception {
        var farFuture = "t=" + Long.MAX_VALUE + ",v1=" + "00".repeat(32);
        var farPast = "t=" + (-Long.MAX_VALUE) + ",v1=" + "00".repeat(32);

        assertEquals(401, post("stripe", null, STRIPE_EVENT, "Stripe-Signature", farFuture).statusCode());
        assertEquals(401, post("stripe", null, STRIPE_EVENT, "Stripe-Signature", farPast).statusCode());
        assertEquals(0, handler.calls());
        assertEquals(0, countRows());
    }

    @Test
    void shouldRejectADeeplyNestedStripeBodyWhenTheSignatureFails() throws Exception {
        var nested = ("{\"a\":" + "[".repeat(100_000) + "1" + "]".repeat(100_000) + "}")
                .getBytes(StandardCharsets.UTF_8);
        var header = "t=" + Long.MAX_VALUE + ",v1=" + "00".repeat(32);

        var response = post("stripe", null, nested, "Stripe-Signature", header);

        assertEquals(401, response.statusCode());
        assertEquals(0, handler.calls());
        assertEquals(0, countRows());
    }

    @Test
    void shouldSetExpiresAtSevenDaysAfterCreatedAt() throws Exception {
        assertEquals(200, postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET).statusCode());

        assertEquals(instant("created_at").plus(ResponseRetention.RECORD), instant("expires_at"));
    }

    @Test
    void shouldReplayEmptyBodyWhenTheStoredResponseIs24HoursOld() throws Exception {
        assertEquals(200, postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET).statusCode());
        jdbc.update(
                "UPDATE idempotency_record SET created_at = ? WHERE key = ?",
                IntakeFixtures.FIXED.minus(ResponseRetention.BODY).atOffset(ZoneOffset.UTC),
                "delivery-1001");

        var replay = postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET);

        assertEquals(200, replay.statusCode());
        assertEquals(0, replay.body().length);
        assertNull(storedBody("delivery-1001"));
        assertEquals("COMPLETED", statusOf("delivery-1001"));
        assertEquals(1, handler.calls());
        assertEquals(1, countRows());
    }

    @Test
    void shouldRunTheHandlerAgainWhenCleanupHasDeletedTheExpiredRow() throws Exception {
        assertEquals(200, postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET).statusCode());
        expire("delivery-1001", IntakeFixtures.FIXED.minus(Duration.ofDays(1)));

        assertEquals(1, cleanup.deleteOneBatch());
        assertEquals(0, countRows());

        jdbc.update("DELETE FROM handler_effect");
        var again = postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET);

        assertEquals(200, again.statusCode());
        assertArrayEquals(IntakeFixtures.ACCEPTED, again.body());
        assertEquals(2, handler.calls());
        assertEquals(1, countRows());
        assertEquals("COMPLETED", statusOf("delivery-1001"));
    }

    @Test
    void shouldKeepACompletedRowWhenExpiresAtIsNotYetBeforeNow() throws Exception {
        assertEquals(200, postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET).statusCode());
        expire("delivery-1001", IntakeFixtures.FIXED);

        assertEquals(0, cleanup.deleteOneBatch());

        var replay = postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET);

        assertEquals(200, replay.statusCode());
        assertArrayEquals(IntakeFixtures.ACCEPTED, replay.body());
        assertEquals(1, handler.calls());
        assertEquals(1, countRows());
    }

    @Test
    void shouldKeepInProgressRowWhenCleanupRunsDuringTheLease() throws Exception {
        seed("delivery-1001", IntakeFixtures.FIXED.plusMillis(90_500), Fingerprint.sha256Hex(PUSH));
        expire("delivery-1001", IntakeFixtures.FIXED.minus(Duration.ofDays(1)));

        assertEquals(0, cleanup.deleteOneBatch());

        var response = postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET);

        assertEquals(409, response.statusCode());
        assertEquals("IN_PROGRESS", statusOf("delivery-1001"));
        assertEquals(0, handler.calls());
    }

    @Test
    void shouldKeepInProgressRowWhenTheLeaseHasEndedAndExpiresAtIsPast() {
        seed("delivery-1001", IntakeFixtures.FIXED.minusSeconds(30), "0".repeat(64));
        expire("delivery-1001", IntakeFixtures.FIXED.minus(Duration.ofDays(1)));

        assertEquals(0, cleanup.deleteOneBatch());

        assertEquals("IN_PROGRESS", statusOf("delivery-1001"));
        assertEquals(1, countRows());
    }

    @Test
    void shouldDeleteExpiredCompletedRowsOneBatchAtATime() throws Exception {
        assertEquals(200, postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET).statusCode());
        assertEquals(200, postGithub("delivery-1002", PUSH, IntakeFixtures.GITHUB_SECRET).statusCode());
        assertEquals(200, postGithub("delivery-1003", PUSH, IntakeFixtures.GITHUB_SECRET).statusCode());
        jdbc.update(
                "UPDATE idempotency_record SET expires_at = ?",
                IntakeFixtures.FIXED.minusSeconds(1).atOffset(ZoneOffset.UTC));

        assertEquals(2, store.deleteExpiredCompleted(IntakeFixtures.FIXED, 2));
        assertEquals(1, countRows());
        assertEquals(1, store.deleteExpiredCompleted(IntakeFixtures.FIXED, 2));
        assertEquals(0, countRows());
    }

    @Test
    void shouldDrainFullBatchesUntilAShortBatchInOneRun() {
        var expired = ExpiredRowCleanup.BATCH + 1;
        var created = IntakeFixtures.FIXED.truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
        var past = IntakeFixtures.FIXED.minusSeconds(1).truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
        var rows = new ArrayList<Object[]>();
        for (var i = 0; i < expired; i++) {
            rows.add(new Object[] {"github", "expired-" + i, "0".repeat(64), created, created, past});
        }
        jdbc.batchUpdate(
                """
                INSERT INTO idempotency_record
                    (source, key, fingerprint, status, locked_until, created_at, expires_at)
                VALUES (?, ?, ?, 'COMPLETED', ?, ?, ?)
                """,
                rows);
        jdbc.update(
                """
                INSERT INTO idempotency_record
                    (source, key, fingerprint, status, locked_until, created_at, expires_at)
                VALUES (?, ?, ?, 'COMPLETED', ?, ?, ?)
                """,
                "github",
                "still-fresh",
                "0".repeat(64),
                created,
                created,
                IntakeFixtures.FIXED.truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC));

        assertEquals(expired, cleanup.deleteOneBatch());

        assertEquals(1, countRows());
        assertEquals("COMPLETED", statusOf("still-fresh"));
    }

    @Test
    void shouldIndexCompletedRowsByExpiresAt() {
        var definition = jdbc.queryForObject(
                "SELECT pg_get_indexdef('public.idempotency_record_expired_idx'::regclass)", String.class);

        assertTrue(definition.startsWith("CREATE INDEX idempotency_record_expired_idx "));
        assertTrue(definition.contains("(expires_at)"));
        assertTrue(definition.contains("WHERE (status = 'COMPLETED'::text)"));
        assertFalse(definition.contains("UNIQUE"));
    }

    @Test
    void shouldStoreNullAndReplayEmptyWhenHandlerResultExceeds64Kb() throws Exception {
        handler.produceOversizedResult();

        var first = postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET);

        assertEquals(200, first.statusCode());
        assertEquals(ResponseRetention.MAX_STORED_BODY_BYTES + 1, first.body().length);
        assertNull(storedBody("delivery-1001"));
        assertEquals("COMPLETED", statusOf("delivery-1001"));

        var replay = postGithub("delivery-1001", PUSH, IntakeFixtures.GITHUB_SECRET);

        assertEquals(200, replay.statusCode());
        assertEquals(0, replay.body().length);
        assertEquals(1, handler.calls());
    }

    @Test
    void shouldRejectWhenSourceHasNoSignatureScheme() throws Exception {
        var response = post("custom", "delivery-1001", PUSH, "Idempotency-Key", "delivery-1001");

        assertEquals(401, response.statusCode());
        assertEquals(0, countRows());
    }

    private HttpResponse<byte[]> postGithubUnchecked(String delivery, byte[] body) {
        try {
            return postGithub(delivery, body, IntakeFixtures.GITHUB_SECRET);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private HttpResponse<byte[]> postGithub(String delivery, byte[] body, String secret) throws Exception {
        return post("github", delivery, body, "X-Hub-Signature-256", github(body, secret));
    }

    private static String github(byte[] body, String secret) {
        return Signatures.github(secret, body);
    }

    private HttpResponse<byte[]> post(String source, String delivery, byte[] body, String headerName, String headerValue)
            throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/webhooks/" + source))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (delivery != null) {
            builder.header("X-GitHub-Delivery", delivery);
        }
        if (headerValue != null) {
            builder.header(headerName, headerValue);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private void expire(String key, Instant expiresAt) {
        jdbc.update(
                "UPDATE idempotency_record SET expires_at = ? WHERE key = ?",
                expiresAt.truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC),
                key);
    }

    private void seed(String key, Instant lockedUntil, String fingerprint) {
        jdbc.update(
                """
                INSERT INTO idempotency_record
                    (source, key, fingerprint, status, locked_until, created_at)
                VALUES (?, ?, ?, 'IN_PROGRESS', ?, CURRENT_TIMESTAMP)
                """,
                "github",
                key,
                fingerprint,
                lockedUntil.truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC));
    }

    private int countRows() {
        var count = jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_record", Integer.class);
        return count == null ? 0 : count;
    }

    private int effectCount() {
        var count = jdbc.queryForObject("SELECT COUNT(*) FROM handler_effect", Integer.class);
        return count == null ? 0 : count;
    }

    private String statusOf(String key) {
        return jdbc.queryForObject(
                "SELECT status FROM idempotency_record WHERE key = ?", String.class, key);
    }

    private String fingerprintOf(String key) {
        return jdbc.queryForObject(
                "SELECT fingerprint FROM idempotency_record WHERE key = ?", String.class, key);
    }

    private String columnFact(String fact) {
        var sql = switch (fact) {
            case "is_nullable" -> """
                    SELECT is_nullable
                    FROM information_schema.columns
                    WHERE table_schema = 'public'
                      AND table_name = 'idempotency_record'
                      AND column_name = 'tenant_id'
                    """;
            case "data_type" -> """
                    SELECT data_type
                    FROM information_schema.columns
                    WHERE table_schema = 'public'
                      AND table_name = 'idempotency_record'
                      AND column_name = 'tenant_id'
                    """;
            case "column_default" -> """
                    SELECT column_default
                    FROM information_schema.columns
                    WHERE table_schema = 'public'
                      AND table_name = 'idempotency_record'
                      AND column_name = 'tenant_id'
                    """;
            default -> throw new IllegalArgumentException(fact);
        };
        return jdbc.queryForObject(sql, String.class);
    }

    private List<String> primaryKeyColumns() {
        return jdbc.query(
                """
                SELECT a.attname
                FROM pg_index i
                JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY (i.indkey)
                WHERE i.indrelid = 'idempotency_record'::regclass
                  AND i.indisprimary
                ORDER BY array_position(i.indkey, a.attnum)
                """,
                (rs, row) -> rs.getString(1));
    }

    private Instant instant(String column) {
        var sql = switch (column) {
            case "created_at" -> "SELECT created_at FROM idempotency_record WHERE key = ?";
            case "expires_at" -> "SELECT expires_at FROM idempotency_record WHERE key = ?";
            default -> throw new IllegalArgumentException(column);
        };
        var value = jdbc.queryForObject(sql, OffsetDateTime.class, "delivery-1001");
        return value.toInstant();
    }

    private byte[] storedBody(String key) {
        return jdbc.queryForObject(
                "SELECT response_body FROM idempotency_record WHERE key = ?",
                (rs, row) -> rs.getBytes("response_body"),
                key);
    }
}
