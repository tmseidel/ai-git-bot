package org.remus.giteabot.prworkflow.agentreview;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.remus.giteabot.agent.loop.AgentLoop;
import org.remus.giteabot.agent.loop.AgentRunContext.ProgressUpdate;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.CommentId;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ReviewProgressTest {

    @Test
    void reusesOneCommentThrottlesActivityAndAlwaysWritesTerminalState() {
        RepositoryApiClient client = mock(RepositoryApiClient.class);
        when(client.postPullRequestComment(eq("owner"), eq("repo"), eq(1L), anyString())).thenReturn(CommentId.NumericCommentId.of(42L));
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-10-13T00:00:00.123456Z"));
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(invocation -> now.get());
        ReviewProgress progress = new ReviewProgress(client, "owner", "repo", 1L, clock);

        progress.start();
        progress.accept(new ProgressUpdate(1, "Waiting for model", 0));
        now.set(now.get().plusSeconds(14));
        progress.accept(new ProgressUpdate(1, "inspected repository: cat", 1));
        now.set(now.get().plusSeconds(1));
        progress.accept(new ProgressUpdate(2, "Waiting for model", 0));
        now.set(now.get().plusSeconds(1));
        progress.accept(new ProgressUpdate(2, "recorded a finding", 2));
        progress.finish(true);

        var bodies = ArgumentCaptor.forClass(String.class);
        verify(client).postPullRequestComment(eq("owner"), eq("repo"), eq(1L), eq("""
                ## 🤖 Agentic Review Progress

                Tracking the review progress for **PR #1**.

                - Latest activity: Preparing repository
                - Rounds: 0 · Tool calls completed: 0
                - Started: 2026-10-13 00:00:00 UTC
                - Elapsed: 0s · Last update: 2026-10-13 00:00:00 UTC"""));
        verify(client, times(3)).updatePullRequestComment(eq("owner"), eq("repo"), eq(1L), eq(CommentId.NumericCommentId.of(42L)), bodies.capture());
        assertThat(bodies.getAllValues()).satisfiesExactly(
                body -> assertThat(body).contains("Rounds: 1", "Elapsed: 0s", "Tool calls completed: 0"),
                // The first completed tool round is never throttled, so it lands at 14s, still round 1.
                body -> assertThat(body).contains("- Latest activity: inspected repository: cat",
                        "Rounds: 1", "Elapsed: 14s", "Tool calls completed: 1"),
                body -> assertThat(body).isEqualTo("""
                        ## 🤖 Agentic Review Progress

                        Tracking the review progress for **PR #1**.

                        - Latest activity: Completed
                        - Rounds: 2 · Tool calls completed: 3
                        - Started: 2026-10-13 00:00:00 UTC
                        - Elapsed: 16s · Last update: 2026-10-13 00:00:16 UTC"""));
    }

    @Test
    void theLatestActivityFollowsTheWorkOnceTheIntervalHasPassed() {
        RepositoryApiClient client = mock(RepositoryApiClient.class);
        when(client.postPullRequestComment(eq("owner"), eq("repo"), eq(1L), anyString()))
                .thenReturn(CommentId.NumericCommentId.of(42L));
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-10-13T00:00:00Z"));
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(invocation -> now.get());
        ReviewProgress progress = new ReviewProgress(client, "owner", "repo", 1L, clock);

        progress.start();
        progress.accept(new ProgressUpdate(1, "inspected repository: cat, rg", 2));
        now.set(now.get().plusSeconds(5));
        progress.accept(new ProgressUpdate(2, "recorded a finding", 1));
        now.set(now.get().plusSeconds(10));
        progress.accept(new ProgressUpdate(3, "set the assessment", 1));

        var bodies = ArgumentCaptor.forClass(String.class);
        verify(client, times(2)).updatePullRequestComment(eq("owner"), eq("repo"), eq(1L),
                eq(CommentId.NumericCommentId.of(42L)), bodies.capture());
        // The first round that completed tool calls always lands, even inside the interval.
        assertThat(bodies.getAllValues().get(0))
                .contains("- Latest activity: inspected repository: cat, rg")
                .contains("Tool calls completed: 2");
        // The 5s update was throttled; the 15s one proves the line keeps following the run.
        assertThat(bodies.getAllValues().get(1))
                .contains("- Latest activity: set the assessment")
                .contains("Rounds: 3")
                .contains("Tool calls completed: 4");
    }

    @Test
    void failedCreationDisablesProgressWithoutStoppingTheRun() {
        RepositoryApiClient client = mock(RepositoryApiClient.class);
        when(client.postPullRequestComment(anyString(), anyString(), anyLong(), anyString()))
                .thenThrow(new IllegalStateException("Comment creation denied"));
        ReviewProgress progress = new ReviewProgress(client, "owner", "repo", 1L, Clock.systemUTC());

        assertThatCode(() -> {
            progress.start();
            progress.accept(new ProgressUpdate(1, "Waiting for model", 0));
            progress.finish(true);
        }).doesNotThrowAnyException();

        verify(client, never()).updatePullRequestComment(anyString(), anyString(), anyLong(), any(CommentId.class), anyString());
    }

    @Test
    void missingCommentIdDisablesUpdatesWithoutStoppingTheRun() {
        RepositoryApiClient client = mock(RepositoryApiClient.class);
        when(client.postPullRequestComment(anyString(), anyString(), anyLong(), anyString()))
                .thenReturn(null);
        ReviewProgress progress = new ReviewProgress(client, "owner", "repo", 1L, Clock.systemUTC());

        assertThatCode(() -> {
            progress.start();
            progress.accept(new ProgressUpdate(1, "Waiting for model", 0));
            progress.finish(true);
        }).doesNotThrowAnyException();

        verify(client).postPullRequestComment(eq("owner"), eq("repo"), eq(1L), anyString());
        verify(client, never()).updatePullRequestComment(anyString(), anyString(), anyLong(), any(CommentId.class), anyString());
    }

    @Test
    void failedActivityUpdateIsThrottledAndLaterUpdatesContinue() {
        RepositoryApiClient client = mock(RepositoryApiClient.class);
        when(client.postPullRequestComment(eq("owner"), eq("repo"), eq(1L), anyString())).thenReturn(CommentId.NumericCommentId.of(42L));
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-10-13T00:00:00Z"));
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(invocation -> now.get());
        ReviewProgress progress = new ReviewProgress(client, "owner", "repo", 1L, clock);
        progress.start();
        doThrow(new IllegalStateException("Comment update denied")).doNothing().when(client)
                .updatePullRequestComment(eq("owner"), eq("repo"), eq(1L), any(CommentId.class), anyString());

        assertThatCode(() -> progress.accept(new ProgressUpdate(1, "Waiting for model", 0)))
                .doesNotThrowAnyException();
        now.set(now.get().plusSeconds(14));
        progress.accept(new ProgressUpdate(1, "inspected repository: cat", 1));
        verify(client, times(2)).updatePullRequestComment(eq("owner"), eq("repo"), eq(1L),
                eq(CommentId.NumericCommentId.of(42L)), anyString());
        now.set(now.get().plusSeconds(1));
        progress.accept(new ProgressUpdate(2, "Waiting for model", 0));
        progress.finish(true);
        verify(client, times(3)).updatePullRequestComment(eq("owner"), eq("repo"), eq(1L), eq(CommentId.NumericCommentId.of(42L)), anyString());
    }

    @Test
    void failedTerminalUpdateDoesNotThrow() {
        RepositoryApiClient client = mock(RepositoryApiClient.class);
        when(client.postPullRequestComment(eq("owner"), eq("repo"), eq(1L), anyString())).thenReturn(CommentId.NumericCommentId.of(42L));
        ReviewProgress progress = new ReviewProgress(client, "owner", "repo", 1L, Clock.systemUTC());
        progress.start();
        doThrow(new IllegalStateException("Comment update denied")).when(client)
                .updatePullRequestComment(eq("owner"), eq("repo"), eq(1L), any(CommentId.class), anyString());

        assertThatCode(() -> progress.finish(false)).doesNotThrowAnyException();
        verify(client).updatePullRequestComment(eq("owner"), eq("repo"), eq(1L), eq(CommentId.NumericCommentId.of(42L)),
                argThat(body -> body.contains("- Latest activity: Failed")));
    }

    @Test
    void aCancelledRunSaysSoInsteadOfCompleted() {
        RepositoryApiClient client = mock(RepositoryApiClient.class);
        when(client.postPullRequestComment(eq("owner"), eq("repo"), eq(1L), anyString())).thenReturn(CommentId.NumericCommentId.of(42L));
        ReviewProgress progress = new ReviewProgress(client, "owner", "repo", 1L, Clock.systemUTC());
        progress.start();

        progress.finish(ReviewProgress.Status.CANCELLED);

        verify(client).updatePullRequestComment(eq("owner"), eq("repo"), eq(1L), eq(CommentId.NumericCommentId.of(42L)),
                argThat(body -> body.contains("- Latest activity: Cancelled")));
    }

    @Test
    void formatsLongElapsedTimeWithoutAssumingTheServersTimezone() {
        RepositoryApiClient client = mock(RepositoryApiClient.class);
        when(client.postPullRequestComment(anyString(), anyString(), anyLong(), anyString())).thenReturn(CommentId.NumericCommentId.of(42L));
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(Instant.parse("2026-10-13T00:00:00Z"),
                Instant.parse("2026-10-13T00:00:00Z"), Instant.parse("2026-10-13T01:01:15Z"));
        ReviewProgress progress = new ReviewProgress(client, "owner", "repo", 1L, clock);
        progress.start();

        progress.finish(false);

        verify(client).updatePullRequestComment(eq("owner"), eq("repo"), eq(1L), eq(CommentId.NumericCommentId.of(42L)),
                argThat(body -> body.contains("Elapsed: 1h 1m 15s")
                        && body.contains("Last update: 2026-10-13 01:01:15 UTC")));
    }

    @Test
    void writesTheCommentInTheBotLanguage() {
        RepositoryApiClient client = mock(RepositoryApiClient.class);
        when(client.postPullRequestComment(eq("owner"), eq("repo"), eq(1234L), anyString()))
                .thenReturn(CommentId.NumericCommentId.of(42L));
        Clock clock = Clock.fixed(Instant.parse("2026-10-13T00:00:00Z"), ZoneOffset.UTC);
        ReviewProgress progress = new ReviewProgress(client, "owner", "repo", 1234L, clock, "pl");

        progress.start();
        progress.accept(new ProgressUpdate(1, AgentLoop.WAITING_FOR_MODEL, 0));
        progress.finish(false);

        var created = ArgumentCaptor.forClass(String.class);
        verify(client).postPullRequestComment(eq("owner"), eq("repo"), eq(1234L), created.capture());
        assertThat(created.getValue())
                .startsWith("## 🤖 " + pl("title") + "\n\n")
                .contains(pl("tracking", "1234"))
                .contains("- " + pl("latestActivity") + ": " + pl("preparing"))
                .doesNotContain("Latest activity");
        var updates = ArgumentCaptor.forClass(String.class);
        verify(client, times(2)).updatePullRequestComment(eq("owner"), eq("repo"), eq(1234L),
                eq(CommentId.NumericCommentId.of(42L)), updates.capture());
        assertThat(updates.getAllValues().get(0)).contains(": " + pl("waitingForModel"));
        assertThat(updates.getAllValues().get(1)).contains(": " + pl("failed"));
    }

    private static String pl(String key, Object... args) {
        String text = BotLanguages.text("pl", "review.progress." + key, args);
        assertThat(text).isNotEqualTo(BotLanguages.text(null, "review.progress." + key, args));
        return text;
    }
}
