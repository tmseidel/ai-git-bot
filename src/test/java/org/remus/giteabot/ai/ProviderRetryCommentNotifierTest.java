package org.remus.giteabot.ai;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.config.AiRetryProperties;
import org.remus.giteabot.config.BotLanguages;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProviderRetryCommentNotifierTest {

    private final List<String> posted = new ArrayList<>();

    private final ProviderRetryCommentNotifier notifier =
            new ProviderRetryCommentNotifier(new AiRetryProperties());

    @AfterEach
    void clearContext() {
        AiRetryContext.clear();
    }

    private void install(String label) {
        AiRetryContext.install(new AiRetryContext.Notice(label, posted::add));
    }

    private static ProviderRetryNotifier.Event scheduledEvent(int attempt) {
        Instant next = Instant.now().plusSeconds(20);
        return new ProviderRetryNotifier.Event(attempt, 10, Duration.ofSeconds(20), next,
                List.of(Duration.ofSeconds(10), Duration.ofSeconds(20),
                        Duration.ofSeconds(40), Duration.ofSeconds(60)),
                new IllegalStateException("503 Service Unavailable: high demand"), false);
    }

    private static ProviderRetryNotifier.Event exhaustedEvent() {
        return new ProviderRetryNotifier.Event(5, 5, null, null,
                List.of(Duration.ofSeconds(10), Duration.ofSeconds(20),
                        Duration.ofSeconds(40), Duration.ofSeconds(60)),
                new IllegalStateException("503 Service Unavailable: high demand"), false);
    }

    @Test
    void scheduledNoticeAnnouncesTheNextAttempt() {
        install("agentic-review");

        notifier.retryScheduled(scheduledEvent(4));

        assertEquals(1, posted.size());
        String comment = posted.getFirst();
        assertTrue(comment.contains("automatic retry scheduled"), comment);
        assertTrue(comment.contains("Next attempt **5 of 10**"), comment);
        assertTrue(comment.contains("UTC"), comment);
        assertTrue(comment.contains("10s → 20s → 40s → 1m"), comment);
        assertTrue(comment.contains("high demand"), comment);
        assertTrue(comment.contains("`agentic-review`"), comment);
        assertTrue(comment.contains("(in 20s)"), comment);
    }

    @Test
    void scheduledNoticeAfterRetryAfter_namesTheProviderRequestInsteadOfTheBackoffPlan() {
        install("agentic-review");

        notifier.retryScheduled(new ProviderRetryNotifier.Event(4, 5, Duration.ofSeconds(4),
                Instant.now().plusSeconds(4),
                List.of(Duration.ofSeconds(4), Duration.ofSeconds(20),
                        Duration.ofSeconds(40), Duration.ofSeconds(60)),
                new IllegalStateException("OpenRouter request failed (HTTP 429)"), true));

        String comment = posted.getFirst();
        assertTrue(comment.contains("Wait requested by the provider (`Retry-After`)"), comment);
        assertTrue(comment.contains("(in 4s)"), comment);
        assertFalse(comment.contains("Backoff between attempts"), comment);
        assertFalse(comment.contains("20s → 40s"), comment);
    }

    @Test
    void scheduledNoticeReportsTheScheduledDelayNotAFreshClockReading() {
        install("agentic-review");
        // nextAttemptAt was taken when the retry was scheduled; a notice posted seconds
        // later must still report the wait that was actually scheduled.
        Instant next = Instant.now().plusSeconds(2);

        notifier.retryScheduled(new ProviderRetryNotifier.Event(4, 5, Duration.ofSeconds(20), next,
                List.of(Duration.ofSeconds(20)),
                new IllegalStateException("503 Service Unavailable: high demand"), false));

        assertEquals(1, posted.size());
        assertTrue(posted.getFirst().contains("(in 20s)"), posted.getFirst());
    }

    @Test
    void repeatedScheduledNoticesInsideTheCooldownAreSuppressed() {
        install("agentic-review");

        notifier.retryScheduled(scheduledEvent(4));
        notifier.retryScheduled(scheduledEvent(5));
        notifier.retryScheduled(scheduledEvent(6));

        assertEquals(1, posted.size());
    }

    /** The first waits are seconds long; announcing them would comment on every brief rate limit. */
    @Test
    void retriesBeforeTheFourthFailedAttemptAreNotAnnounced() {
        install("agentic-review");

        notifier.retryScheduled(scheduledEvent(1));
        notifier.retryScheduled(scheduledEvent(2));
        notifier.retryScheduled(scheduledEvent(3));
        assertTrue(posted.isEmpty(), String.join("\n", posted));

        notifier.retryScheduled(scheduledEvent(4));
        assertEquals(1, posted.size(), "the silent retries must not use up the cooldown");
        assertTrue(posted.getFirst().contains("Next attempt **5 of 10**"), posted.getFirst());
    }

    @Test
    void scheduledNoticeIsPostedAgainAfterTheCooldownElapsed() {
        AiRetryProperties noCooldown = new AiRetryProperties();
        noCooldown.setNoticeCooldown(Duration.ZERO);
        ProviderRetryCommentNotifier noCooldownNotifier =
                new ProviderRetryCommentNotifier(noCooldown);
        install("agentic-review");

        noCooldownNotifier.retryScheduled(scheduledEvent(4));
        noCooldownNotifier.retryScheduled(scheduledEvent(5));

        assertEquals(2, posted.size());
    }

    @Test
    void exhaustedNoticeReportsTheGivingUp() {
        install("unit-test-author");

        notifier.retriesExhausted(exhaustedEvent());

        assertEquals(1, posted.size());
        String comment = posted.getFirst();
        assertTrue(comment.contains("automatic retries exhausted"), comment);
        assertTrue(comment.contains("**5 attempts**"), comment);
        assertTrue(comment.contains("No further retry is scheduled"), comment);
        assertTrue(comment.contains("`unit-test-author`"), comment);
    }

    @Test
    void exhaustedNoticeIsPostedOnlyOnce() {
        install("agentic-review");

        notifier.retriesExhausted(exhaustedEvent());
        notifier.retriesExhausted(exhaustedEvent());

        assertEquals(1, posted.size());
    }

    @Test
    void nothingIsPostedWithoutAWorkflowContext() {
        notifier.retryScheduled(scheduledEvent(4));
        notifier.retriesExhausted(exhaustedEvent());

        assertTrue(posted.isEmpty());
    }

    @Test
    void failingCommentApiNeverPropagates() {
        AiRetryContext.install(new AiRetryContext.Notice("agentic-review", body -> {
            throw new IllegalStateException("comment API down");
        }));

        notifier.retryScheduled(scheduledEvent(4));

        assertTrue(posted.isEmpty());
    }

    @Test
    void scheduleRendersMinutesForWholeMinuteWaits() {
        assertEquals("(single attempt)", ProviderRetryCommentNotifier.schedule(List.of()));
        assertEquals("5s → 1m → 2m", ProviderRetryCommentNotifier.schedule(
                List.of(Duration.ofSeconds(5), Duration.ofSeconds(60), Duration.ofSeconds(120))));
    }

    @Test
    void errorSnippetIsFlattenedAndTruncated() {
        Throwable error = new IllegalStateException("line one\nline two `quoted`");

        assertEquals("line one line two 'quoted'", ProviderRetryCommentNotifier.snippet(error));
        assertEquals("unknown error", ProviderRetryCommentNotifier.snippet(null));

        String longMessage = "x".repeat(900);
        assertEquals(500,
                ProviderRetryCommentNotifier.snippet(new IllegalStateException(longMessage)).length());
    }

    @Test
    void noticesOfABotWithResponseLanguage_areWrittenInThatLanguage() {
        AiRetryContext.install(new AiRetryContext.Notice("agentic-review", "pl", posted::add));

        notifier.retryScheduled(scheduledEvent(4));
        notifier.retriesExhausted(exhaustedEvent());

        assertEquals(2, posted.size());
        assertThat(posted.getFirst())
                .startsWith("⏳ **" + BotLanguages.text("pl", "notice.retry.scheduled.title") + "**")
                .contains(BotLanguages.text("pl", "notice.retry.scheduled.paused"))
                .contains(BotLanguages.text("pl", "notice.retry.scheduled.backoff", "10s → 20s → 40s → 1m"))
                .contains(BotLanguages.text("pl", "notice.retry.providerError",
                        "`503 Service Unavailable: high demand`"))
                .contains("_" + BotLanguages.text("pl", "notice.retry.workflow", "`agentic-review`") + "_")
                .doesNotContain("automatic retry scheduled", "Next attempt", "Backoff between attempts",
                        "Provider error", "Workflow:");
        assertThat(posted.get(1))
                .startsWith("⚠️ **" + BotLanguages.text("pl", "notice.retry.exhausted.title") + "**")
                .contains("```\n503 Service Unavailable: high demand\n```")
                .contains(BotLanguages.text("pl", "notice.retry.exhausted.next"))
                .doesNotContain("automatic retries exhausted", "stayed unavailable", "No further retry");
    }

    @Test
    void singleAttemptPlan_followsTheLanguage() {
        assertEquals(BotLanguages.text("pl", "notice.retry.singleAttempt"),
                ProviderRetryCommentNotifier.schedule(List.of(), "pl"));
        assertThat(ProviderRetryCommentNotifier.schedule(List.of(), "pl")).isNotEqualTo("(single attempt)");
    }

    @Test
    void missingErrorFiller_followsTheLanguage() {
        assertEquals(BotLanguages.text("pl", "notice.retry.unknownError"),
                ProviderRetryCommentNotifier.snippet(null, "pl"));
        assertThat(ProviderRetryCommentNotifier.snippet(null, "pl")).isNotEqualTo("unknown error");
        assertEquals("IllegalStateException",
                ProviderRetryCommentNotifier.snippet(new IllegalStateException(), "pl"));
    }
}
