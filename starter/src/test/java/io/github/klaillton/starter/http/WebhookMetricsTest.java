package io.github.klaillton.starter.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.klaillton.core.intake.IntakeCommand;
import io.github.klaillton.core.intake.IntakeDecision;
import io.github.klaillton.core.intake.MemoryIdempotencyStore;
import io.github.klaillton.core.intake.WebhookResult;
import io.github.klaillton.starter.config.WebhookIdempotencyProperties;
import io.github.klaillton.starter.config.WebhookIdempotencyProperties.Source;
import jakarta.servlet.ServletOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class WebhookMetricsTest {

    private static final String RECEIVED = "webhook.idempotency.received";
    private static final String REPLAYS = "webhook.idempotency.replays";
    private static final String IN_PROGRESS = "webhook.idempotency.in_progress";
    private static final String FINGERPRINT_MISMATCH = "webhook.idempotency.fingerprint_mismatch";
    private static final String SIGNATURE_FAILURE = "webhook.idempotency.signature_failure";

    private final RecordingCounterSink recorder = new RecordingCounterSink();
    private final ScriptedIntake intake = new ScriptedIntake();
    private WebhookIdempotencyProperties properties;
    private WebhookController controller;

    @BeforeEach
    void setUp() {
        properties = properties("github", "stripe");
        controller = new WebhookController(intake, properties, new WebhookMetrics(recorder));
    }

    @Test
    void shouldCountAReplayForAConfiguredSource() throws Exception {
        intake.next(new IntakeDecision.Completed(new byte[] {1}, true));

        var response = post("github");

        assertEquals(200, response.getStatus());
        assertEquals(1, count(RECEIVED, "github"));
        assertEquals(1, count(REPLAYS, "github"));
        assertEquals(0, count(SIGNATURE_FAILURE, "github"));
        assertOnlySourceTag(REPLAYS, "github");
    }

    @Test
    void shouldCountOnlyReceivedWhenTheFirstDeliveryCompletes() throws Exception {
        intake.next(new IntakeDecision.Completed(new byte[] {1}, false));

        assertEquals(200, post("stripe").getStatus());

        assertEquals(1, count(RECEIVED, "stripe"));
        assertEquals(0, count(REPLAYS, "stripe"));
    }

    @Test
    void shouldCountSignatureFailureInProgressAndFingerprintMismatch() throws Exception {
        intake.next(new IntakeDecision.Rejected(IntakeDecision.Reason.SIGNATURE));
        assertEquals(401, post("github").getStatus());

        intake.next(new IntakeDecision.InProgress(9));
        var inProgress = post("github");
        assertEquals(409, inProgress.getStatus());
        assertEquals("9", inProgress.getHeader("Retry-After"));

        intake.next(new IntakeDecision.Rejected(IntakeDecision.Reason.FINGERPRINT));
        assertEquals(422, post("github").getStatus());

        assertEquals(3, count(RECEIVED, "github"));
        assertEquals(1, count(SIGNATURE_FAILURE, "github"));
        assertEquals(1, count(IN_PROGRESS, "github"));
        assertEquals(1, count(FINGERPRINT_MISMATCH, "github"));
    }

    @Test
    void shouldCountOnlyReceivedForAMissingKeyAndABodyThatIsTooLarge() throws Exception {
        intake.next(new IntakeDecision.MissingKey());
        assertEquals(400, post("github").getStatus());

        intake.next(new IntakeDecision.Rejected(IntakeDecision.Reason.BODY_TOO_LARGE));
        assertEquals(413, post("github").getStatus());

        var request = new FixedLengthRequest(properties.getBodyLimitBytes() + 1L, new byte[0]);
        var response = new MockHttpServletResponse();
        controller.ingest("github", "idem-key", "delivery-1", null, null, request, response);

        assertEquals(413, response.getStatus());
        assertEquals(3, count(RECEIVED, "github"));
        assertEquals(0, count(SIGNATURE_FAILURE, "github"));
        assertEquals(0, count(FINGERPRINT_MISMATCH, "github"));
    }

    @Test
    void shouldTagAnUnconfiguredPathAsUnknown() throws Exception {
        assertEquals(401, post("not-a-source").getStatus());

        assertEquals(1, count(RECEIVED, "unknown"));
        assertEquals(1, count(SIGNATURE_FAILURE, "unknown"));
        assertEquals(0, count(RECEIVED, "not-a-source"));
        assertTrue(recorder.onlySourceValueIs("unknown"));
    }

    @Test
    void shouldTagAConfiguredSourceThatHasNoSignatureScheme() throws Exception {
        properties = properties("billing");
        controller = new WebhookController(intake, properties, new WebhookMetrics(recorder));

        assertEquals(401, post("billing").getStatus());

        assertEquals(1, count(SIGNATURE_FAILURE, "billing"));
        assertEquals(0, count(SIGNATURE_FAILURE, "unknown"));
    }

    @Test
    void shouldTagGithubAsUnknownWhenThatSourceIsNotConfigured() throws Exception {
        properties = properties("stripe");
        controller = new WebhookController(intake, properties, new WebhookMetrics(recorder));
        intake.next(new IntakeDecision.Rejected(IntakeDecision.Reason.SIGNATURE));

        assertEquals(401, post("github").getStatus());

        assertEquals(1, count(SIGNATURE_FAILURE, "unknown"));
        assertEquals(0, count(SIGNATURE_FAILURE, "github"));
    }

    @Test
    void shouldStillRespondWhenNoRegistryIsPresent() throws Exception {
        controller = new WebhookController(intake, properties, new WebhookMetrics(null));
        intake.next(new IntakeDecision.Completed(new byte[] {1}, true));

        assertEquals(200, post("github").getStatus());
        assertTrue(recorder.counters().isEmpty());
    }

    @Test
    void shouldCountTheOutcomeBeforeWritingTheResponse() {
        intake.next(new IntakeDecision.Completed(new byte[] {1}, true));
        var body = "{}".getBytes(StandardCharsets.UTF_8);
        var request = new FixedLengthRequest(body.length, body);

        var failure = assertThrows(
                IllegalStateException.class,
                () -> controller.ingest(
                        "github", "idem-key", "delivery-1", "sha256=ab", "t=1,v1=ab", request, new FailingResponse()));

        assertEquals("socket closed", failure.getMessage());
        assertEquals(1, count(RECEIVED, "github"));
        assertEquals(1, count(REPLAYS, "github"));
    }

    @Test
    void shouldKeepTheReceivedCountWhenTheHandlerThrows() {
        intake.fail(new IllegalStateException("handler failed"));

        var failure = assertThrows(IllegalStateException.class, () -> post("github"));

        assertEquals("handler failed", failure.getMessage());
        assertEquals(1, count(RECEIVED, "github"));
        assertEquals(0, count(REPLAYS, "github"));
    }

    private MockHttpServletResponse post(String source) throws Exception {
        var body = "{}".getBytes(StandardCharsets.UTF_8);
        var request = new FixedLengthRequest(body.length, body);
        var response = new MockHttpServletResponse();
        controller.ingest(source, "idem-key", "delivery-1", "sha256=ab", "t=1,v1=ab", request, response);
        return response;
    }

    private int count(String name, String source) {
        return recorder.count(name, source);
    }

    private void assertOnlySourceTag(String name, String source) {
        assertTrue(recorder.hasOnlySourceTag(name, source));
    }

    private static WebhookIdempotencyProperties properties(String... names) {
        var configured = new WebhookIdempotencyProperties();
        configured.setBodyLimitBytes(64);
        var sources = new LinkedHashMap<String, Source>();
        for (var name : names) {
            sources.put(name, new Source());
        }
        configured.setSources(sources);
        return configured;
    }

    private static final class FailingResponse extends MockHttpServletResponse {

        @Override
        public ServletOutputStream getOutputStream() {
            throw new IllegalStateException("socket closed");
        }
    }

    private static final class FixedLengthRequest extends MockHttpServletRequest {

        private final long length;

        FixedLengthRequest(long length, byte[] body) {
            this.length = length;
            setContent(body);
        }

        @Override
        public int getContentLength() {
            return length > Integer.MAX_VALUE ? -1 : (int) length;
        }

        @Override
        public long getContentLengthLong() {
            return length;
        }
    }

    private static final class ScriptedIntake extends WebhookIntakeService {

        private IntakeDecision next = new IntakeDecision.MissingKey();
        private RuntimeException failure;

        ScriptedIntake() {
            super(new MemoryIdempotencyStore(), Clock.systemUTC(), event -> new WebhookResult(new byte[0]));
        }

        void next(IntakeDecision decision) {
            this.next = decision;
            this.failure = null;
        }

        void fail(RuntimeException failure) {
            this.failure = failure;
        }

        @Override
        public IntakeDecision receive(IntakeCommand command) {
            if (failure != null) {
                throw failure;
            }
            return next;
        }
    }

    private static final class RecordingCounterSink implements WebhookMetrics.CounterSink {

        private final Map<String, Integer> counters = new LinkedHashMap<>();
        private final Map<String, String> tags = new LinkedHashMap<>();

        @Override
        public void increment(String name, String tagKey, String tagValue) {
            if (!"source".equals(tagKey)) {
                return;
            }
            counters.merge(name + "|" + tagValue, 1, Integer::sum);
            tags.put(name + "|" + tagValue, tagValue);
        }

        int count(String name, String source) {
            return counters.getOrDefault(name + "|" + source, 0);
        }

        boolean hasOnlySourceTag(String name, String source) {
            return tags.containsKey(name + "|" + source) && source.equals(tags.get(name + "|" + source));
        }

        boolean onlySourceValueIs(String source) {
            return tags.values().stream().allMatch(source::equals);
        }

        Map<String, Integer> counters() {
            return counters;
        }
    }
}
