package org.remus.giteabot.admin;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.ai.AiAuditContext;
import org.remus.giteabot.ai.AiAuditRecorder;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.AuditRun;
import org.remus.giteabot.ai.ProviderRetryNotifier;
import org.remus.giteabot.ai.RetryAiClient;
import org.remus.giteabot.ai.TestAuditRuns;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.config.AiFallbackProperties;
import org.remus.giteabot.config.AiRetryProperties;
import org.remus.giteabot.util.MutableClock;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchRuntimeException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Switching to the fallback integration on exhausted credit (#767). */
class FallbackAiClientTest {

    private static final long PRIMARY = 1L;
    private static final long FALLBACK = 2L;
    private static final long VERSION = 100L;
    private static final List<AiMessage> HISTORY = List.of(AiMessage.builder().role("user").content("earlier").build());
    private static final List<ToolDescriptor> TOOLS = List.of(new ToolDescriptor("lookup", "Read context", null));

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-23T10:00:00Z"));
    private AiCreditCooldown cooldown;
    private final Map<Long, FallbackAiClient.Target> integrations = new HashMap<>();
    private final List<Long> resolved = new ArrayList<>();

    @BeforeEach
    void setUp() {
        AiFallbackProperties properties = new AiFallbackProperties();
        properties.setCooldown(Duration.ofMinutes(30));
        cooldown = new AiCreditCooldown(properties, clock);
    }

    @AfterEach
    void clearAudit() {
        AiAuditContext.clear();
    }

    private static HttpClientErrorException noCredit(String integration) {
        return HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "no credit on " + integration,
                HttpHeaders.EMPTY, new byte[0], StandardCharsets.UTF_8);
    }

    /** A provider client that fails with {@code failure} (when set) and recognises {@code credit} as exhausted credit. */
    private static AiClient provider(String answer, RuntimeException failure, RuntimeException credit) {
        AiClient client = mock(AiClient.class);
        if (failure != null) {
            when(client.chat(anyList(), any(), anyList(), any(), any())).thenThrow(failure);
        } else {
            when(client.chat(anyList(), any(), anyList(), any(), any())).thenReturn(ChatTurn.text(answer));
        }
        if (credit != null) {
            when(client.isCreditExhaustedError(credit)).thenReturn(true);
        }
        return client;
    }

    private FallbackAiClient withFallback(long id, String name, AiClient client, long fallbackId) {
        return new FallbackAiClient(client, id, VERSION, name, fallbackId, this::resolve, cooldown);
    }

    private Optional<FallbackAiClient.Target> resolve(long id) {
        resolved.add(id);
        return Optional.ofNullable(integrations.get(id));
    }

    private static ChatTurn call(AiClient client) {
        return client.chat(HISTORY, "review this", TOOLS, "system", 512);
    }

    @Test
    void exhaustedCreditRepeatsTheCallOnceWithTheFallback() {
        HttpClientErrorException refused = noCredit("primary");
        AiClient primary = provider(null, refused, refused);
        AiClient fallback = provider("fallback answer", null, null);
        integrations.put(FALLBACK, new FallbackAiClient.Target("Reserve", fallback));

        ChatTurn turn = call(withFallback(PRIMARY, "Main", primary, FALLBACK));

        assertThat(turn.assistantText()).isEqualTo("fallback answer");
        verify(primary, times(1)).chat(HISTORY, "review this", TOOLS, "system", 512);
        verify(fallback, times(1)).chat(HISTORY, "review this", TOOLS, "system", 512);
    }

    @Test
    void otherFailuresAreRethrownWithoutTouchingTheFallback() {
        HttpClientErrorException unauthorized = HttpClientErrorException.create(HttpStatus.UNAUTHORIZED,
                "invalid key", HttpHeaders.EMPTY, new byte[0], StandardCharsets.UTF_8);
        AiClient primary = provider(null, unauthorized, null);
        AiClient fallback = provider("fallback answer", null, null);
        integrations.put(FALLBACK, new FallbackAiClient.Target("Reserve", fallback));
        FallbackAiClient client = withFallback(PRIMARY, "Main", primary, FALLBACK);

        RuntimeException thrown = catchRuntimeException(() -> call(client));

        assertThat(thrown).isSameAs(unauthorized);
        assertThat(resolved).isEmpty();
        verify(fallback, never()).chat(anyList(), any(), anyList(), any(), any());
        assertThat(cooldown.isCoolingDown(PRIMARY, VERSION)).isFalse();
    }

    @Test
    void duringTheCooldownCallsGoStraightToTheFallback() {
        HttpClientErrorException refused = noCredit("primary");
        AiClient primary = provider(null, refused, refused);
        AiClient fallback = provider("fallback answer", null, null);
        integrations.put(FALLBACK, new FallbackAiClient.Target("Reserve", fallback));
        FallbackAiClient client = withFallback(PRIMARY, "Main", primary, FALLBACK);

        call(client);
        clock.advance(Duration.ofMinutes(29));
        call(client);
        call(client);

        verify(primary, times(1)).chat(anyList(), any(), anyList(), any(), any());
        verify(fallback, times(3)).chat(anyList(), any(), anyList(), any(), any());
    }

    @Test
    void theContextWindowOfTheFallbackAppliesOnlyWhileItServesTheCalls() {
        HttpClientErrorException refused = noCredit("primary");
        AiClient primary = provider(null, refused, refused);
        when(primary.contextWindowTokens()).thenReturn(200_000);
        AiClient fallback = provider("answer", null, null);
        when(fallback.contextWindowTokens()).thenReturn(30_000);
        integrations.put(FALLBACK, new FallbackAiClient.Target("Reserve", fallback));
        FallbackAiClient client = withFallback(PRIMARY, "Main", primary, FALLBACK);

        assertThat(client.contextWindowTokens()).isEqualTo(200_000);
        call(client);
        assertThat(client.contextWindowTokens()).isEqualTo(30_000);
        clock.advance(Duration.ofMinutes(31));
        assertThat(client.contextWindowTokens()).isEqualTo(200_000);
    }

    @Test
    void theContextWindowComesFromTheLastFallbackInAChain() {
        HttpClientErrorException refused = noCredit("A and B");
        AiClient last = provider("answer", null, null);
        when(last.contextWindowTokens()).thenReturn(20_000);
        integrations.put(2L, new FallbackAiClient.Target("B",
                withFallback(2L, "B", provider(null, refused, refused), 3L)));
        integrations.put(3L, new FallbackAiClient.Target("C", last));
        FallbackAiClient client = withFallback(1L, "A", provider(null, refused, refused), 2L);

        call(client);

        assertThat(client.contextWindowTokens()).isEqualTo(20_000);
    }

    @Test
    void afterTheCooldownThePrimaryIsTriedAgain() {
        HttpClientErrorException refused = noCredit("primary");
        AiClient primary = mock(AiClient.class);
        when(primary.chat(anyList(), any(), anyList(), any(), any()))
                .thenThrow(refused)
                .thenReturn(ChatTurn.text("primary answer"));
        when(primary.isCreditExhaustedError(refused)).thenReturn(true);
        AiClient fallback = provider("fallback answer", null, null);
        integrations.put(FALLBACK, new FallbackAiClient.Target("Reserve", fallback));
        FallbackAiClient client = withFallback(PRIMARY, "Main", primary, FALLBACK);

        call(client);
        clock.advance(Duration.ofMinutes(30));

        assertThat(call(client).assistantText()).isEqualTo("primary answer");
        verify(primary, times(2)).chat(anyList(), any(), anyList(), any(), any());
        verify(fallback, times(1)).chat(anyList(), any(), anyList(), any(), any());
    }

    @Test
    void savingThePrimaryEndsItsCooldown() {
        cooldown.markExhausted(PRIMARY, VERSION);

        assertThat(cooldown.isCoolingDown(PRIMARY, VERSION)).isTrue();
        assertThat(cooldown.isCoolingDown(PRIMARY, VERSION + 1)).as("a newly saved version").isFalse();
        assertThat(cooldown.isCoolingDown(FALLBACK, VERSION)).as("other integrations").isFalse();
    }

    @Test
    void clearingTheCooldownEndsItForTheSameVersion() {
        cooldown.markExhausted(PRIMARY, VERSION);

        cooldown.clear(PRIMARY);

        assertThat(cooldown.isCoolingDown(PRIMARY, VERSION)).as("saved again, no new version").isFalse();
        assertThat(cooldown.isCoolingDown(FALLBACK, VERSION)).as("other integrations").isFalse();
    }

    @Test
    void whenEveryIntegrationOfTheChainIsExhaustedTheLastRefusalIsThrown() {
        HttpClientErrorException refusedA = noCredit("A");
        HttpClientErrorException refusedB = noCredit("B");
        HttpClientErrorException refusedC = noCredit("C");
        AiClient a = provider(null, refusedA, refusedA);
        AiClient b = provider(null, refusedB, refusedB);
        AiClient c = provider(null, refusedC, refusedC);
        integrations.put(2L, new FallbackAiClient.Target("B", withFallback(2L, "B", b, 3L)));
        integrations.put(3L, new FallbackAiClient.Target("C", c));

        RuntimeException thrown = catchRuntimeException(() -> call(withFallback(1L, "A", a, 2L)));

        assertThat(thrown).isSameAs(refusedC);
        verify(a, times(1)).chat(anyList(), any(), anyList(), any(), any());
        verify(b, times(1)).chat(anyList(), any(), anyList(), any(), any());
        verify(c, times(1)).chat(anyList(), any(), anyList(), any(), any());
    }

    @Test
    void aCycleEndsOnceEachIntegrationHadItsTurn() {
        // Saving refuses cycles; this guards rows that form one anyway.
        HttpClientErrorException refusedA = noCredit("A");
        HttpClientErrorException refusedB = noCredit("B");
        AiClient a = provider(null, refusedA, refusedA);
        AiClient b = provider(null, refusedB, refusedB);
        FallbackAiClient clientA = withFallback(1L, "A", a, 2L);
        integrations.put(1L, new FallbackAiClient.Target("A", clientA));
        integrations.put(2L, new FallbackAiClient.Target("B", withFallback(2L, "B", b, 1L)));

        RuntimeException thrown = catchRuntimeException(() -> call(clientA));

        assertThat(thrown).isSameAs(refusedB);
        verify(a, times(1)).chat(anyList(), any(), anyList(), any(), any());
        verify(b, times(1)).chat(anyList(), any(), anyList(), any(), any());
    }

    @Test
    void aDeletedFallbackLeavesTheRefusalAsItIs() {
        HttpClientErrorException refused = noCredit("primary");
        AiClient primary = provider(null, refused, refused);

        RuntimeException thrown = catchRuntimeException(() -> call(withFallback(PRIMARY, "Main", primary, FALLBACK)));

        assertThat(thrown).isSameAs(refused);
        assertThat(resolved).containsExactly(FALLBACK);
    }

    @Test
    void aFallbackWithAnotherToolCallingModeIsNotUsed() {
        HttpClientErrorException refused = noCredit("primary");
        AiClient primary = provider(null, refused, refused);
        when(primary.supportsNativeTools()).thenReturn(true);
        AiClient legacyFallback = provider("fallback answer", null, null);
        when(legacyFallback.supportsNativeTools()).thenReturn(false);
        integrations.put(FALLBACK, new FallbackAiClient.Target("Legacy", legacyFallback));

        RuntimeException thrown = catchRuntimeException(() -> call(withFallback(PRIMARY, "Main", primary, FALLBACK)));

        assertThat(thrown).isSameAs(refused);
        verify(legacyFallback, never()).chat(anyList(), any(), anyList(), any(), any());
    }

    @Test
    void theRepeatedCallKeepsTheAuditRoundAndIsRecordedUnderEachIntegration() {
        List<String> attempts = new ArrayList<>();
        HttpClientErrorException refused = noCredit("primary");
        AiClient primaryProvider = provider(null, refused, refused);
        AiClient fallbackProvider = provider("fallback answer", null, null);
        AiClient primary = new RetryAiClient(primaryProvider, new AiRetryProperties(), silentNotifier(),
                recorder("Main", attempts));
        AiClient fallback = new RetryAiClient(fallbackProvider, new AiRetryProperties(), silentNotifier(),
                recorder("Reserve", attempts));
        integrations.put(FALLBACK, new FallbackAiClient.Target("Reserve", fallback));

        try (AuditRun run = TestAuditRuns.openUnstored("review", null)) {
            call(withFallback(PRIMARY, "Main", primary, FALLBACK));

            assertThat(run.getRound()).isEqualTo(1);
        }
        assertThat(attempts).containsExactly("Main failed round 1", "Reserve succeeded round 1");
    }

    @Test
    void classificationAlsoCoversTheFallbackProviderOnceUsed() {
        HttpClientErrorException refused = noCredit("primary");
        RuntimeException fallbackOutOfCredit = new IllegalStateException("fallback out of credit");
        AiClient primary = provider(null, refused, refused);
        AiClient fallback = provider("fallback answer", null, fallbackOutOfCredit);
        integrations.put(FALLBACK, new FallbackAiClient.Target("Reserve", fallback));
        FallbackAiClient client = withFallback(PRIMARY, "Main", primary, FALLBACK);

        assertThat(client.isCreditExhaustedError(fallbackOutOfCredit)).isFalse();
        call(client);

        assertThat(client.isCreditExhaustedError(fallbackOutOfCredit)).isTrue();
        assertThat(client.isCreditExhaustedError(refused)).isTrue();
    }

    private static AiAuditRecorder recorder(String integration, List<String> attempts) {
        return new AiAuditRecorder() {
            private String round() {
                AuditRun run = AiAuditContext.currentRun();
                return run == null ? "" : " round " + run.getRound();
            }

            @Override
            public void recordUsage(long inputTokens, long outputTokens, long cacheCreationInputTokens,
                                    long cacheReadInputTokens, String rawRequest, String rawResponse) {
            }

            @Override
            public void attemptSucceeded(StopReason stopReason) {
                attempts.add(integration + " succeeded" + round());
            }

            @Override
            public void attemptFailed(Throwable error) {
                attempts.add(integration + " failed" + round());
            }
        };
    }

    private static ProviderRetryNotifier silentNotifier() {
        return new ProviderRetryNotifier() {
            @Override
            public void retryScheduled(Event event) {
            }

            @Override
            public void retriesExhausted(Event event) {
            }
        };
    }
}
