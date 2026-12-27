package io.github.klaillton.sampleapp.e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.cucumber.java.Before;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import io.cucumber.spring.ScenarioScope;
import io.github.klaillton.core.intake.BodyLimit;
import io.github.klaillton.core.intake.Fingerprint;
import io.github.klaillton.core.intake.ResponseRetention;
import io.github.klaillton.sampleapp.SampleWebhookHandler;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;

@ScenarioScope
public class IntakeSteps {

    private static final byte[] PUSH = "{\"event\":\"push\"}".getBytes(StandardCharsets.UTF_8);
    private static final byte[] OTHER = "{\"event\":\"other\"}".getBytes(StandardCharsets.UTF_8);
    private static final String SECRET = "example-github-secret";
    private static final String STRIPE_SECRET = "example-stripe-secret";
    private static final byte[] STRIPE_EVENT = "{\"id\":\"evt_1001\"}".getBytes(StandardCharsets.UTF_8);

    private final int port;
    private final SampleWebhookHandler handler;
    private final JdbcTemplate jdbc;
    private final ReadinessGate gate;
    private final Clock clock;
    private final Duration timestampTolerance;
    private final HttpClient http = HttpClient.newHttpClient();

    private String source = "github";
    private String deliveryId = "delivery-1001";
    private byte[] body = PUSH;
    private boolean sign = true;
    private Instant staleStripeTimestamp;
    private Integer expectedStatus;
    private HttpResponse<byte[]> response;
    private List<HttpResponse<byte[]>> overlapped = List.of();
    private byte[] storedBefore;
    private int callsBefore;

    public IntakeSteps(
            @Value("${local.server.port}") int port,
            SampleWebhookHandler handler,
            JdbcTemplate jdbc,
            ReadinessGate gate,
            Clock clock,
            @Value("${webhook.idempotency.timestamp-tolerance}") Duration timestampTolerance) {
        this.port = port;
        this.handler = handler;
        this.jdbc = jdbc;
        this.gate = gate;
        this.clock = clock;
        this.timestampTolerance = timestampTolerance;
    }

    @Before
    public void reset() {
        jdbc.update("DELETE FROM idempotency_record");
        jdbc.update("DELETE FROM webhook_effect");
        handler.resetDeliveriesHandled();
        gate.ready();
        source = "github";
        deliveryId = "delivery-1001";
        body = PUSH;
        sign = true;
        staleStripeTimestamp = null;
        expectedStatus = null;
        response = null;
        overlapped = List.of();
        storedBefore = null;
        callsBefore = 0;
    }

    @Given("the handler fails the next delivery")
    public void failNextDelivery() {
        handler.failNextDelivery();
    }

    @Given("the next handler result is larger than 64 KB")
    public void oversizedResult() {
        handler.produceOversizedResult();
    }

    @Given("the stored response is 24 hours old")
    public void storedResponseIsOneDayOld() {
        jdbc.update(
                "UPDATE idempotency_record SET created_at = ? WHERE source = ? AND key = ?",
                clock.instant().minus(ResponseRetention.BODY).truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC),
                source,
                deliveryId);
    }

    @Given("a source {string} with a valid signature")
    public void validSignature(String source) {
        this.source = source;
        sign = true;
        body = PUSH;
    }

    @Given("delivery {string} has not been seen")
    public void notSeen(String delivery) {
        deliveryId = delivery;
        jdbc.update("DELETE FROM idempotency_record WHERE source = ? AND key = ?", source, delivery);
        jdbc.update("DELETE FROM webhook_effect WHERE source = ? AND key = ?", source, delivery);
    }

    @Given("a source {string} has completed delivery {string}")
    public void completed(String source, String delivery) throws Exception {
        this.source = source;
        deliveryId = delivery;
        sign = true;
        body = PUSH;
        post();
        assertEquals(200, response.statusCode());
    }

    @Given("the delivery has no idempotency key")
    public void noIdempotencyKey() {
        deliveryId = null;
    }

    @Given("a source {string} whose signature does not verify")
    public void badSignature(String source) {
        this.source = source;
        sign = false;
        expectedStatus = 401;
        body = PUSH;
    }

    @Given("the signed timestamp is older than the tolerance")
    public void signedTimestampOlderThanTolerance() {
        body = STRIPE_EVENT;
        staleStripeTimestamp = clock.instant().minus(timestampTolerance).minusSeconds(1);
        expectedStatus = 401;
    }

    @Given("a source {string} has delivery {string} in progress with a valid lease")
    public void inProgress(String source, String delivery) {
        this.source = source;
        deliveryId = delivery;
        body = PUSH;
        sign = true;
        var lockedUntil = clock.instant().plusMillis(90_500).truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
        jdbc.update(
                """
                INSERT INTO idempotency_record
                    (source, key, fingerprint, status, locked_until, created_at)
                VALUES (?, ?, ?, 'IN_PROGRESS', ?, CURRENT_TIMESTAMP)
                """,
                source,
                delivery,
                Fingerprint.sha256Hex(PUSH),
                lockedUntil);
    }

    @Given("a source {string} whose body limit is 1 MiB")
    public void bodyLimit(String source) {
        this.source = source;
        body = new byte[BodyLimit.DEFAULT_BYTES + 1];
        sign = false;
        expectedStatus = 413;
    }

    @When("the provider delivers that webhook")
    public void deliver() throws Exception {
        post();
    }

    @When("the provider delivers a webhook")
    public void deliverAny() throws Exception {
        post();
    }

    @When("the provider delivers the same body for that delivery again")
    public void deliverSame() throws Exception {
        callsBefore = handler.deliveriesHandled();
        post();
    }

    @When("the provider delivers a different body for that same delivery")
    public void deliverDifferent() throws Exception {
        storedBefore = storedBody();
        body = OTHER;
        sign = true;
        post();
    }

    @When("the provider delivers that delivery again")
    public void deliverAgain() throws Exception {
        post();
    }

    @When("the provider delivers a body larger than that limit")
    public void deliverLarge() throws Exception {
        post();
    }

    @When("the provider delivers that webhook again")
    public void deliverWebhookAgain() throws Exception {
        post();
    }

    @When("two providers deliver that webhook before the first handler finishes")
    public void overlap() throws Exception {
        handler.holdNextDelivery();
        CompletableFuture<HttpResponse<byte[]>> first = CompletableFuture.supplyAsync(this::sendUnchecked);
        CompletableFuture<HttpResponse<byte[]>> second = null;
        var finished = false;
        try {
            assertTrue(handler.awaitHeldDelivery());
            second = CompletableFuture.supplyAsync(this::sendUnchecked);
            Thread.sleep(300);
            assertEquals(1, handler.deliveriesHandled());
            handler.releaseHeldDelivery();
            var left = first.get(20, TimeUnit.SECONDS);
            var right = second.get(20, TimeUnit.SECONDS);
            overlapped = List.of(left, right);
            response = left;
            finished = true;
        } finally {
            handler.releaseHeldDelivery();
            if (!finished) {
                awaitQuiet(first);
                awaitQuiet(second);
            }
        }
    }

    @Then("the handler result is returned")
    public void handlerResult() {
        assertEquals(200, response.statusCode());
        assertEquals(new String(SampleWebhookHandler.ACCEPTED, StandardCharsets.UTF_8), bodyText(response.body()));
    }

    @Then("the stored handler result is returned")
    public void storedResultReturned() {
        assertEquals(200, response.statusCode());
        assertEquals(new String(SampleWebhookHandler.ACCEPTED, StandardCharsets.UTF_8), bodyText(response.body()));
    }

    @Then("the delivery is stored as completed")
    public void storedCompleted() {
        assertEquals("COMPLETED", statusOf());
        assertEquals(new String(SampleWebhookHandler.ACCEPTED, StandardCharsets.UTF_8), bodyText(storedBody()));
        assertEquals(1, effects(source, deliveryId));
    }

    @Then("the idempotency row expires seven days after it was created")
    public void expiresInSevenDays() {
        var created = columnInstant("created_at");
        assertEquals(created.plus(ResponseRetention.RECORD), columnInstant("expires_at"));
    }

    @Then("the caller receives the handler result")
    public void callerReceivesHandlerResult() {
        assertEquals(200, response.statusCode());
        assertEquals(ResponseRetention.MAX_STORED_BODY_BYTES + 1, response.body().length);
    }

    @Then("the delivery is completed with an empty stored body")
    public void completedWithoutStoredBody() {
        assertEquals("COMPLETED", statusOf());
        assertNull(storedBody());
        assertEquals(1, effects(source, deliveryId));
    }

    @Then("the replay body is empty")
    public void replayBodyIsEmpty() {
        assertEquals(200, response.statusCode());
        assertEquals(0, response.body().length);
    }

    @Then("the handler does not run again")
    public void handlerStays() {
        assertEquals(callsBefore, handler.deliveriesHandled());
        assertEquals(1, effects(source, deliveryId));
    }

    @Then("the handler ran again after the failure")
    public void handlerRanAgain() {
        assertEquals(2, handler.deliveriesHandled());
    }

    @Then("both callers receive the handler result")
    public void bothResults() {
        assertEquals(2, overlapped.size());
        for (var one : overlapped) {
            assertEquals(200, one.statusCode());
            assertEquals(new String(SampleWebhookHandler.ACCEPTED, StandardCharsets.UTF_8), bodyText(one.body()));
        }
    }

    @Then("the handler runs once")
    public void handlerOnce() {
        assertEquals(1, handler.deliveriesHandled());
        assertEquals(1, effects(source, deliveryId));
    }

    @Then("the delivery is rejected")
    public void rejected() {
        if (expectedStatus != null) {
            assertEquals(expectedStatus.intValue(), response.statusCode());
            return;
        }
        assertTrue(response.statusCode() >= 400);
    }

    @Then("no idempotency record is stored")
    public void nothingStored() {
        var count = jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_record", Integer.class);
        assertEquals(0, count);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM webhook_effect", Integer.class));
    }

    @Then("the delivery is rejected with HTTP 400")
    public void missingKey() {
        assertEquals(400, response.statusCode());
        assertEquals(0, handler.deliveriesHandled());
    }

    @Then("the delivery is rejected with HTTP 401")
    public void rejectedWith401() {
        assertEquals(401, response.statusCode());
        assertEquals(0, handler.deliveriesHandled());
    }

    @Then("the delivery is rejected with HTTP 422 as a fingerprint mismatch")
    public void fingerprintMismatch() {
        assertEquals(422, response.statusCode());
    }

    @Then("the stored result is left unchanged")
    public void unchanged() {
        assertEquals("COMPLETED", statusOf());
        assertEquals(bodyText(storedBefore), bodyText(storedBody()));
        assertEquals(1, effects(source, deliveryId));
    }

    @Then("the delivery is rejected with HTTP 409")
    public void rejectedWith409() {
        assertEquals(409, response.statusCode());
    }

    @Then("the Retry-After header gives the whole seconds until the lease ends")
    public void retryAfterWholeSeconds() {
        assertEquals("91", response.headers().firstValue("retry-after").orElseThrow());
    }

    @Then("the response status is 413")
    public void status413() {
        assertEquals(413, response.statusCode());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM webhook_effect", Integer.class));
    }

    @Given("the sample application has finished starting")
    public void started() throws Exception {
        gate.ready();
        response = probe();
        assertEquals(200, response.statusCode());
    }

    @Given("the sample application is not ready")
    public void notReady() {
        gate.notReady();
    }

    @When("a probe checks readiness")
    public void checkReadiness() throws Exception {
        response = probe();
    }

    @Then("the probe receives HTTP 200")
    public void probe200() {
        assertEquals(200, response.statusCode());
    }

    @Then("the probe reports status UP")
    public void statusUp() {
        assertEquals("UP", healthStatus(response.body()));
    }

    @Then("the probe reports status DOWN")
    public void statusDown() {
        assertEquals(503, response.statusCode());
        assertEquals("DOWN", healthStatus(response.body()));
    }

    private void post() throws Exception {
        response = sendRequest();
    }

    private HttpResponse<byte[]> sendUnchecked() {
        try {
            return sendRequest();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private HttpResponse<byte[]> sendRequest() throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/webhooks/" + source))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (deliveryId != null) {
            builder.header("X-GitHub-Delivery", deliveryId);
        }
        if (staleStripeTimestamp != null) {
            builder.header("Stripe-Signature", stripe(body, staleStripeTimestamp));
        } else if (sign) {
            builder.header("X-Hub-Signature-256", github(body));
        } else {
            builder.header("X-Hub-Signature-256", "sha256=00");
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static void awaitQuiet(CompletableFuture<HttpResponse<byte[]>> call) {
        if (call == null) {
            return;
        }
        try {
            call.get(20, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            // The scenario assertion is the failure. This only stops the request from leaking.
        }
    }

    private HttpResponse<byte[]> probe() throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health"))
                .GET()
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private Instant columnInstant(String column) {
        var sql = switch (column) {
            case "created_at" -> "SELECT created_at FROM idempotency_record WHERE source = ? AND key = ?";
            case "expires_at" -> "SELECT expires_at FROM idempotency_record WHERE source = ? AND key = ?";
            default -> throw new IllegalArgumentException(column);
        };
        return jdbc.queryForObject(sql, OffsetDateTime.class, source, deliveryId).toInstant();
    }

    private String statusOf() {
        return jdbc.queryForObject(
                "SELECT status FROM idempotency_record WHERE source = ? AND key = ?", String.class, source, deliveryId);
    }

    private int effects(String effectSource, String effectKey) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM webhook_effect WHERE source = ? AND key = ?",
                Integer.class,
                effectSource,
                effectKey);
    }

    private byte[] storedBody() {
        return jdbc.queryForObject(
                "SELECT response_body FROM idempotency_record WHERE source = ? AND key = ?",
                (rs, row) -> rs.getBytes("response_body"),
                source,
                deliveryId);
    }

    private static String bodyText(byte[] value) {
        return value == null ? "" : new String(value, StandardCharsets.UTF_8);
    }

    private static String healthStatus(byte[] payload) {
        var compact = new String(payload, StandardCharsets.UTF_8).replace(" ", "").replace("\n", "");
        var marker = "\"status\":\"";
        var start = compact.indexOf(marker);
        assertTrue(start >= 0);
        var from = start + marker.length();
        return compact.substring(from, compact.indexOf('"', from));
    }

    private static String stripe(byte[] payload, Instant timestamp) throws GeneralSecurityException {
        var seconds = timestamp.getEpochSecond();
        var prefix = (seconds + ".").getBytes(StandardCharsets.US_ASCII);
        var signed = new byte[prefix.length + payload.length];
        System.arraycopy(prefix, 0, signed, 0, prefix.length);
        System.arraycopy(payload, 0, signed, prefix.length, payload.length);
        return "t=" + seconds + ",v1=" + hex(hmac(STRIPE_SECRET, signed));
    }

    private static String github(byte[] payload) throws GeneralSecurityException {
        return "sha256=" + hex(hmac(SECRET, payload));
    }

    private static byte[] hmac(String secret, byte[] payload) throws GeneralSecurityException {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return mac.doFinal(payload);
    }

    private static String hex(byte[] raw) {
        var builder = new StringBuilder(raw.length * 2);
        for (byte value : raw) {
            builder.append(Character.forDigit((value >> 4) & 0xf, 16));
            builder.append(Character.forDigit(value & 0xf, 16));
        }
        return builder.toString();
    }
}
