package org.remus.giteabot.ai;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.config.AiRetryProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RetryAiClientTest {

    /** AI client whose calls fail with the scripted errors before succeeding. */
    private static class ScriptedAiClient implements AiClient {

        private final Deque<RuntimeException> failures = new ArrayDeque<>();
        private final String answer;
        private StopReason stopReason = StopReason.END_TURN;
        int calls;

        ScriptedAiClient(String answer, RuntimeException... failures) {
            this.answer = answer;
            this.failures.addAll(List.of(failures));
        }

        @Override
        public int contextWindowTokens() {
            return 0;
        }

        @Override
        public ChatTurn chat(List<AiMessage> conversationHistory, String newUserMessage,
                             List<ToolDescriptor> tools, String systemPrompt, Integer maxTokensOverride) {
            return new ChatTurn(next(), List.of(), stopReason, 0L, 0L);
        }

        /** Every answer ends for {@code reason}, e.g. cut off by the token budget. */
        ScriptedAiClient endingWith(StopReason reason) {
            this.stopReason = reason;
            return this;
        }

        private String next() {
            calls++;
            if (!failures.isEmpty()) {
                throw failures.removeFirst();
            }
            return answer;
        }
    }

    private static class RecordingNotifier implements ProviderRetryNotifier {

        final List<Event> scheduled = new ArrayList<>();
        final List<Event> exhausted = new ArrayList<>();

        @Override
        public void retryScheduled(Event event) {
            scheduled.add(event);
        }

        @Override
        public void retriesExhausted(Event event) {
            exhausted.add(event);
        }
    }

    /** Records the audit callbacks in the order the client makes them. */
    private static final class AuditEvents implements AiAuditRecorder {
        final List<String> events = new ArrayList<>();

        @Override
        public void recordUsage(long inputTokens, long outputTokens, long cacheCreationInputTokens,
                                long cacheReadInputTokens, String rawRequest, String rawResponse) {
            events.add("usage");
        }

        @Override
        public void attemptStarted() {
            AuditRun run = AiAuditContext.currentRun();
            events.add("started" + (run != null ? " round " + run.getRound() : ""));
        }

        @Override
        public void attemptSucceeded(StopReason stopReason) {
            events.add("succeeded:" + stopReason);
        }

        @Override
        public void attemptFailed(Throwable error) {
            events.add("failed");
        }
    }

    private final List<Long> sleeps = new ArrayList<>();
    private final AuditEvents audit = new AuditEvents();

    @AfterEach
    void clearContext() {
        AiRetryContext.clear();
        AiAuditContext.clear();
    }

    private RetryAiClient clientFor(ScriptedAiClient delegate, AiRetryProperties properties,
                                    ProviderRetryNotifier notifier) {
        return new RetryAiClient(delegate, properties, notifier, audit, sleeps::add, new Random(42));
    }

    private static AiRetryProperties properties() {
        AiRetryProperties properties = new AiRetryProperties();
        properties.setMaxAttempts(5);
        properties.setInitialDelay(Duration.ofSeconds(10));
        properties.setMultiplier(2.0);
        properties.setMaxDelay(Duration.ofSeconds(60));
        properties.setJitter(0.0);
        return properties;
    }

    /** The exact provider payload from the reported issue. */
    private static HttpServerErrorException highDemand() {
        String body = """
                { "error": { "code": 503, "message": "This model is currently experiencing high \
                demand. Spikes in demand are usually temporary. Please try again later.", \
                "status": "UNAVAILABLE" }}""";
        return HttpServerErrorException.create(HttpStatus.SERVICE_UNAVAILABLE, "Service Unavailable",
                HttpHeaders.EMPTY, body.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    }

    private static HttpServerErrorException unavailable() {
        return HttpServerErrorException.create(HttpStatus.SERVICE_UNAVAILABLE, "Service Unavailable",
                HttpHeaders.EMPTY, "upstream unavailable".getBytes(StandardCharsets.UTF_8),
                StandardCharsets.UTF_8);
    }

    @Test
    void chat_retriesProviderOverloadAndReturnsTheAnswer() {
        ScriptedAiClient delegate = new ScriptedAiClient("review text", highDemand(), highDemand());
        RecordingNotifier notifier = new RecordingNotifier();

        String result = clientFor(delegate, properties(), notifier)
                .chat(List.of(), "review this", List.of(), "system", null).assistantText();

        assertEquals("review text", result);
        assertEquals(3, delegate.calls);
        assertEquals(List.of(10_000L, 20_000L), sleeps);
        assertEquals(2, notifier.scheduled.size());
        assertEquals(1, notifier.scheduled.getFirst().attempt());
        assertEquals(5, notifier.scheduled.getFirst().maxAttempts());
        assertEquals(Duration.ofSeconds(10), notifier.scheduled.getFirst().delay());
        assertFalse(notifier.scheduled.getFirst().providerRequestedDelay());
        assertTrue(notifier.exhausted.isEmpty());
    }

    @Test
    void chat_givesUpAfterTheAttemptBudgetAndRethrowsTheProviderError() {
        ScriptedAiClient delegate = new ScriptedAiClient("never",
                unavailable(), unavailable(), unavailable(), unavailable(), unavailable());
        RecordingNotifier notifier = new RecordingNotifier();

        HttpServerErrorException thrown = assertThrows(HttpServerErrorException.class,
                () -> clientFor(delegate, properties(), notifier).chat(List.of(), "hi", List.of(), null, null));

        assertEquals(503, thrown.getStatusCode().value());
        assertEquals(5, delegate.calls);
        assertEquals(List.of(10_000L, 20_000L, 40_000L, 60_000L), sleeps);
        assertEquals(4, notifier.scheduled.size());
        assertEquals(1, notifier.exhausted.size());
        assertEquals(5, notifier.exhausted.getFirst().attempt());
        assertNull(notifier.exhausted.getFirst().delay());
        assertNull(notifier.exhausted.getFirst().nextAttemptAt());
    }

    @Test
    void chat_doesNotRetryFailuresThatAreNotProviderOverloads() {
        ScriptedAiClient delegate = new ScriptedAiClient("never",
                new IllegalStateException("401 Unauthorized"));
        RecordingNotifier notifier = new RecordingNotifier();

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> clientFor(delegate, properties(), notifier).chat(List.of(), "hi", List.of(), null, null));

        assertEquals("401 Unauthorized", thrown.getMessage());
        assertEquals(1, delegate.calls);
        assertTrue(sleeps.isEmpty());
        assertTrue(notifier.scheduled.isEmpty());
    }

    private static HttpHeaders retryAfter(String value) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, value);
        return headers;
    }

    private static HttpClientErrorException clientError(HttpStatus status, HttpHeaders headers) {
        return HttpClientErrorException.create(status, status.getReasonPhrase(), headers,
                "{}".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    }

    @Test
    void chat_retriesARateLimitWithRetryAfter_noEarlierThanTheHeaderSays() {
        ScriptedAiClient delegate = new ScriptedAiClient("answer",
                clientError(HttpStatus.TOO_MANY_REQUESTS, retryAfter("5")));
        RecordingNotifier notifier = new RecordingNotifier();

        String result = clientFor(delegate, properties(), notifier).chat(List.of(), "hi", List.of(), null, null).assistantText();

        assertEquals("answer", result);
        assertEquals(2, delegate.calls);
        assertEquals(List.of(5_000L), sleeps);
        assertEquals(1, notifier.scheduled.size());
        assertEquals(Duration.ofSeconds(5), notifier.scheduled.getFirst().plannedDelays().getFirst());
        assertTrue(notifier.scheduled.getFirst().providerRequestedDelay());
    }

    @Test
    void chat_retryAfterOnAProviderOverload_replacesTheBackoff() {
        HttpServerErrorException overloaded = HttpServerErrorException.create(HttpStatus.SERVICE_UNAVAILABLE,
                "Service Unavailable", retryAfter("3"),
                highDemand().getResponseBodyAsByteArray(), StandardCharsets.UTF_8);
        ScriptedAiClient delegate = new ScriptedAiClient("answer", overloaded);

        clientFor(delegate, properties(), new RecordingNotifier()).chat(List.of(), "hi", List.of(), null, null);

        // The backoff plan would have waited 10s.
        assertEquals(List.of(3_000L), sleeps);
    }

    @Test
    void chat_jittersARetryAfterOnlyUpwards() {
        AiRetryProperties jittered = properties();
        jittered.setJitter(0.5);
        for (int i = 0; i < 20; i++) {
            ScriptedAiClient delegate = new ScriptedAiClient("answer",
                    clientError(HttpStatus.TOO_MANY_REQUESTS, retryAfter("10")));
            new RetryAiClient(delegate, jittered, new RecordingNotifier(), audit, sleeps::add, new Random(i))
                    .chat(List.of(), "hi", List.of(), null, null);
        }

        assertEquals(20, sleeps.size());
        assertTrue(sleeps.stream().allMatch(slept -> slept >= 10_000 && slept <= 15_000), sleeps.toString());
        assertTrue(sleeps.stream().anyMatch(slept -> slept > 10_000), "no spread at all: " + sleeps);
    }

    @Test
    void chat_retriesAnyClientErrorThatCarriesRetryAfter() {
        ScriptedAiClient delegate = new ScriptedAiClient("answer",
                clientError(HttpStatus.BAD_REQUEST, retryAfter("1")));

        String result = clientFor(delegate, properties(), new RecordingNotifier()).chat(List.of(), "hi", List.of(), null, null).assistantText();

        assertEquals("answer", result);
        assertEquals(2, delegate.calls);
    }

    @Test
    void chat_clampsALongRetryAfterToTheMaximumDelay() {
        ScriptedAiClient delegate = new ScriptedAiClient("answer",
                clientError(HttpStatus.TOO_MANY_REQUESTS, retryAfter("7200")));

        clientFor(delegate, properties(), new RecordingNotifier()).chat(List.of(), "hi", List.of(), null, null);

        assertEquals(List.of(60_000L), sleeps);
    }

    @Test
    void chat_ignoresAnUnreadableRetryAfter() {
        ScriptedAiClient delegate = new ScriptedAiClient("never",
                clientError(HttpStatus.TOO_MANY_REQUESTS, retryAfter("soon")));

        assertThrows(HttpClientErrorException.class,
                () -> clientFor(delegate, properties(), new RecordingNotifier()).chat(List.of(), "hi", List.of(), null, null));

        assertEquals(1, delegate.calls);
        assertTrue(sleeps.isEmpty());
    }

    @Test
    void chat_exhaustedNoticeReportsTheWaitsThatWereUsed() {
        AiRetryProperties threeAttempts = properties();
        threeAttempts.setMaxAttempts(3);
        ScriptedAiClient delegate = new ScriptedAiClient("never",
                clientError(HttpStatus.TOO_MANY_REQUESTS, retryAfter("2")),
                clientError(HttpStatus.TOO_MANY_REQUESTS, retryAfter("4")),
                clientError(HttpStatus.TOO_MANY_REQUESTS, retryAfter("6")));
        RecordingNotifier notifier = new RecordingNotifier();

        assertThrows(HttpClientErrorException.class, () -> new RetryAiClient(delegate, threeAttempts, notifier,
                audit, sleeps::add, new Random(42)).chat(List.of(), "hi", List.of(), null, null));

        assertEquals(3, delegate.calls);
        assertEquals(List.of(Duration.ofSeconds(2), Duration.ofSeconds(4)),
                notifier.exhausted.getFirst().plannedDelays());
    }

    @Test
    void chat_doesNotRetryExhaustedCredit_evenWithRetryAfter() {
        HttpClientErrorException noCredit = clientError(HttpStatus.TOO_MANY_REQUESTS, retryAfter("5"));
        ScriptedAiClient delegate = new ScriptedAiClient("never", noCredit) {
            @Override
            public boolean isCreditExhaustedError(Throwable error) {
                return error == noCredit;
            }
        };
        RecordingNotifier notifier = new RecordingNotifier();
        RetryAiClient client = clientFor(delegate, properties(), notifier);

        HttpClientErrorException thrown = assertThrows(HttpClientErrorException.class,
                () -> client.chat(List.of(), "hi", List.of(), null, null));

        assertSame(noCredit, thrown);
        assertEquals(1, delegate.calls);
        assertTrue(sleeps.isEmpty());
        assertTrue(notifier.scheduled.isEmpty());
        assertTrue(client.isCreditExhaustedError(noCredit), "the decorator forwards the classification");
    }

    @Test
    void chat_doesNotRetryRateLimitsWithoutRetryAfter() {
        ScriptedAiClient delegate = new ScriptedAiClient("never",
                HttpClientErrorException.create(HttpStatus.TOO_MANY_REQUESTS, "Too Many Requests",
                        HttpHeaders.EMPTY,
                        "{\"error\":{\"status\":\"RESOURCE_EXHAUSTED\"}}".getBytes(StandardCharsets.UTF_8),
                        StandardCharsets.UTF_8));
        RecordingNotifier notifier = new RecordingNotifier();

        assertThrows(HttpClientErrorException.class,
                () -> clientFor(delegate, properties(), notifier).chat(List.of(), "hi", List.of(), null, null));

        assertEquals(1, delegate.calls);
        assertTrue(sleeps.isEmpty());
        assertTrue(notifier.scheduled.isEmpty());
    }

    @Test
    void chat_doesNotRetryWhenTheRetryIsDisabled() {
        AiRetryProperties disabled = properties();
        disabled.setEnabled(false);
        ScriptedAiClient delegate = new ScriptedAiClient("never", unavailable());
        RecordingNotifier notifier = new RecordingNotifier();

        assertThrows(HttpServerErrorException.class,
                () -> clientFor(delegate, disabled, notifier).chat(List.of(), "hi", List.of(), null, null));

        assertEquals(1, delegate.calls);
        assertTrue(notifier.exhausted.isEmpty());
    }

    @Test
    void chat_abortsTheRetryWhenTheWaitIsInterrupted() {
        ScriptedAiClient delegate = new ScriptedAiClient("never", unavailable());
        RecordingNotifier notifier = new RecordingNotifier();
        RetryAiClient.Sleeper interrupting = millis -> {
            throw new InterruptedException("stop");
        };
        RetryAiClient client = new RetryAiClient(delegate, properties(), notifier, audit, interrupting,
                new Random(42));

        try {
            HttpServerErrorException thrown = assertThrows(HttpServerErrorException.class,
                    () -> client.chat(List.of(), "hi", List.of(), null, null));

            assertEquals(503, thrown.getStatusCode().value());
            assertTrue(Thread.currentThread().isInterrupted(), "interrupt flag must be restored");
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void plannedDelays_growExponentiallyAndCapAtMaxDelay() {
        RetryAiClient client = clientFor(new ScriptedAiClient("ok"), properties(),
                new RecordingNotifier());

        assertEquals(List.of(Duration.ofSeconds(10), Duration.ofSeconds(20),
                        Duration.ofSeconds(40), Duration.ofSeconds(60)),
                client.plannedDelays(5));
        assertEquals(List.of(), client.plannedDelays(1));
    }

    @Test
    void jitter_keepsTheWaitInsideTheConfiguredSpread() {
        AiRetryProperties jittered = properties();
        jittered.setJitter(0.2);
        ScriptedAiClient delegate = new ScriptedAiClient("answer", unavailable());

        clientFor(delegate, jittered, new RecordingNotifier()).chat(List.of(), "hi", List.of(), null, null);

        assertEquals(1, sleeps.size());
        assertTrue(sleeps.getFirst() >= 8_000 && sleeps.getFirst() <= 12_000,
                "expected 10s ±20% but waited " + sleeps.getFirst() + "ms");
    }

    @Test
    void successfulCallDoesNotSleepOrNotify() {
        ScriptedAiClient delegate = new ScriptedAiClient("answer");
        RecordingNotifier notifier = new RecordingNotifier();

        String result = clientFor(delegate, properties(), notifier).chat(List.of(), "hi", List.of(), null, null).assistantText();

        assertEquals("answer", result);
        assertEquals(1, delegate.calls);
        assertTrue(sleeps.isEmpty());
        assertTrue(notifier.scheduled.isEmpty());
    }

    @Test
    void everyRequestIsReportedAsAnAttemptOfTheSameRound() {
        ScriptedAiClient delegate = new ScriptedAiClient("review text", highDemand());

        try (AuditRun run = TestAuditRuns.openUnstored("review", null)) {
            clientFor(delegate, properties(), new RecordingNotifier()).chat(List.of(), "review this", List.of(), "system", null);

            assertEquals(1, run.getRound());
        }
        assertEquals(List.of("started round 1", "failed", "started round 1", "succeeded:END_TURN"), audit.events);
    }

    @Test
    void everyLogicalCallStartsTheNextRoundAndReportsItsStopReason() {
        // Text-only calls, as the classic review makes them: their stop reason is recorded too (#649).
        ScriptedAiClient delegate = new ScriptedAiClient("answer").endingWith(StopReason.MAX_TOKENS);
        RetryAiClient client = clientFor(delegate, properties(), new RecordingNotifier());

        try (AuditRun run = TestAuditRuns.openUnstored("review", null)) {
            client.chat(List.of(), "diff", List.of(), "sys", null);
            client.chat(List.of(), "hi", List.of(), null, null);

            assertEquals(2, run.getRound());
        }
        assertEquals(List.of("started round 1", "succeeded:MAX_TOKENS", "started round 2", "succeeded:MAX_TOKENS"),
                audit.events);
    }

    @Test
    void announcedRetryKeepsTheRound() {
        ScriptedAiClient delegate = new ScriptedAiClient("answer",
                new HttpClientErrorException(HttpStatus.UNAUTHORIZED));
        RetryAiClient client = clientFor(delegate, properties(), new RecordingNotifier());

        try (AuditRun run = TestAuditRuns.openUnstored("review", null)) {
            assertThrows(HttpClientErrorException.class, () -> client.chat(List.of(), "hi", List.of(), null, null));
            run.markRetry();
            client.chat(List.of(), "hi", List.of(), null, null);

            assertEquals(1, run.getRound());
        }
        assertEquals(List.of("started round 1", "failed", "started round 1", "succeeded:END_TURN"), audit.events);
    }
}
