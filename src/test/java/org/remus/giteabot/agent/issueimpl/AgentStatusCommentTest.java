package org.remus.giteabot.agent.issueimpl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.remus.giteabot.agent.model.ImplementationPlan;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.CommentId;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The coding agent's single status comment per run. */
class AgentStatusCommentTest {

    private static final CommentId ID = CommentId.NumericCommentId.of(99L);

    private RepositoryApiClient client;
    private MutableClock clock;

    @BeforeEach
    void setUp() {
        client = mock(RepositoryApiClient.class);
        clock = new MutableClock(Instant.parse("2026-12-18T10:00:00Z"));
        when(client.postIssueComment(anyString(), anyString(), any(), anyString())).thenReturn(ID);
        when(client.postPullRequestComment(anyString(), anyString(), any(), anyString())).thenReturn(ID);
    }

    @Test
    void theFirstWorkItemPostsTheCommentAndLaterOnesEditIt() {
        AgentStatusComment status = issueStatus(null);

        status.add("🚀 Assigned");
        clock.advance(Duration.ofSeconds(65));
        status.add("✏️ **File changes** (1):\n- `write-file A.java`");

        verify(client, times(1)).postIssueComment(eq("o"), eq("r"), eq(7L), anyString());
        assertThat(lastIssueUpdate()).isEqualTo("""
                ## 🤖 AI Agent status

                **State:** ⏳ Working \s
                **Started:** 2026-12-18 10:00:00 UTC · **Last update:** 10:01:05 · **Elapsed:** 1m 5s

                ### Activity

                - `10:00:00` 🚀 Assigned
                - `10:01:05` ✏️ **File changes** (1):
                  - `write-file A.java`""");
    }

    @Test
    void aPullRequestTargetUsesPullRequestComments() {
        AgentStatusComment status = new AgentStatusComment(client, "o", "r", 8L, true, null, clock);

        status.add("one");
        status.add("two");
        status.finish(AgentStatusComment.Status.COMPLETED);

        verify(client).postPullRequestComment(eq("o"), eq("r"), eq(8L), anyString());
        verify(client, times(2)).updatePullRequestComment(eq("o"), eq("r"), eq(8L), eq(ID), anyString());
        verify(client, never()).postIssueComment(anyString(), anyString(), any(), anyString());
    }

    @Test
    void validationErrorsAFollowingRoundFixedNeverAppear() {
        AgentStatusComment status = issueStatus(null);
        status.add("work");

        status.recordValidationRound(List.of(request("mvn", "verify")), List.of(failure(1, "COMPILATION ERROR")));
        String whileFailing = lastIssueUpdateOrNull();
        status.recordValidationRound(List.of(request("mvn", "verify")), List.of(new ToolResult(true, 0, "OK", "")));
        status.finish(AgentStatusComment.Status.COMPLETED);

        // A failing round is not an edit of its own: the comment still shows the work item only.
        assertThat(whileFailing).isNull();
        assertThat(lastIssueUpdate())
                .contains("**State:** ✅ Completed")
                .contains("✅ **Validation passed**: mvn verify")
                .doesNotContain("COMPILATION ERROR")
                .doesNotContain("could not fix");
    }

    @Test
    void onlyTheLastUnfixedValidationErrorAppearsAndOnlyOnceTheRunEnded() {
        AgentStatusComment status = issueStatus(null);
        status.add("work");
        status.recordValidationRound(List.of(request("mvn", "verify")), List.of(failure(1, "first error")));
        status.add("retry");
        status.recordValidationRound(List.of(request("mvn", "verify"), request("npm", "test")),
                List.of(new ToolResult(true, 0, "OK", ""), failure(2, "second error")));

        assertThat(lastIssueUpdate()).doesNotContain("error");

        status.finish(AgentStatusComment.Status.FAILED);

        assertThat(lastIssueUpdate())
                .contains("**State:** ❌ Failed")
                .contains("""
                        ### ❌ Validation errors the agent could not fix

                        **`npm test`** — exit code 2

                        ```
                        second error
                        ```""")
                .doesNotContain("first error")
                .doesNotContain("**`mvn verify`**");
    }

    @Test
    void changesWithoutAPassingValidationAreReportedAsNotValidated() {
        AgentStatusComment status = issueStatus(null);
        status.add("work");

        status.recordNotValidated(true);
        assertThat(lastIssueUpdate()).contains("⚠️ **Not validated**: this bot has no validation tools");

        status.recordNotValidated(false);
        assertThat(lastIssueUpdate())
                .contains("⚠️ **Not validated**: no validation tool passed for these changes")
                .doesNotContain("Validation passed");
    }

    @Test
    void errorOutputKeepsItsEndAndCannotCloseItsFence() {
        AgentStatusComment status = issueStatus(null);
        status.add("work");
        String output = "start of the log\n" + "x".repeat(AgentStatusComment.MAX_OUTPUT_CHARS) + "\n```\nBUILD FAILURE";

        status.recordValidationRound(List.of(request("mvn", "verify")), List.of(failure(1, output)));
        status.finish(AgentStatusComment.Status.FAILED);

        assertThat(lastIssueUpdate())
                .contains("````\n... (truncated)\nx")
                .endsWith("\n```\nBUILD FAILURE\n````")
                .doesNotContain("start of the log");
    }

    @Test
    void theErrorMessageOfAFailedToolIsShownWithItsOutput() {
        AgentStatusComment status = issueStatus(null);
        status.add("work");

        status.recordValidationRound(List.of(request("mvn", "compile")),
                List.of(new ToolResult(false, 1, "[ERROR] A.java:[3,1] ';' expected", "Exit code 1")));
        status.finish(AgentStatusComment.Status.FAILED);

        assertThat(lastIssueUpdate()).endsWith("```\nExit code 1\n[ERROR] A.java:[3,1] ';' expected\n```");
    }

    @Test
    void aRunWithoutWorkItemsPostsNothing() {
        AgentStatusComment status = issueStatus(null);

        status.recordValidationRound(List.of(), List.of());
        status.finish(AgentStatusComment.Status.FAILED);

        verifyNoInteractions(client);
        assertThat(status.posted()).isFalse();
    }

    @Test
    void theFirstFinishWinsAndLaterItemsAreIgnored() {
        AgentStatusComment status = issueStatus(null);
        status.add("work");

        status.finish(AgentStatusComment.Status.COMPLETED);
        status.finish(AgentStatusComment.Status.FAILED);
        status.add("late");

        verify(client, times(1)).updateIssueComment(anyString(), anyString(), any(), any(), anyString());
        assertThat(lastIssueUpdate()).contains("✅ Completed").doesNotContain("late");
    }

    @Test
    void aFailedPostIsNotRetriedWithEveryStep() {
        when(client.postIssueComment(anyString(), anyString(), any(), anyString()))
                .thenThrow(new IllegalStateException("provider down"));
        AgentStatusComment status = issueStatus(null);

        status.add("one");
        status.add("two");
        status.finish(AgentStatusComment.Status.FAILED);

        verify(client, times(1)).postIssueComment(anyString(), anyString(), any(), anyString());
        verify(client, never()).updateIssueComment(anyString(), anyString(), any(), any(), anyString());
    }

    @Test
    void aFailedEditDoesNotStopLaterEdits() {
        AgentStatusComment status = issueStatus(null);
        status.add("one");
        org.mockito.Mockito.doThrow(new IllegalStateException("rate limited")).doNothing()
                .when(client).updateIssueComment(anyString(), anyString(), any(), any(), anyString());

        status.add("two");
        status.add("three");

        verify(client, times(2)).updateIssueComment(anyString(), anyString(), any(), any(), anyString());
        assertThat(lastIssueUpdate()).contains("three");
    }

    @Test
    void oldEntriesCollapseIntoOneLine() {
        AgentStatusComment status = issueStatus(null);
        for (int i = 1; i <= AgentStatusComment.MAX_ENTRIES + 3; i++) {
            status.add("item " + i + ";");
        }

        assertThat(lastIssueUpdate())
                .contains("- _3 earlier entries_\n- `10:00:00` item 4;")
                .doesNotContain("item 3;");
    }

    @Test
    void theFixedTextsFollowTheResponseLanguage() {
        AgentStatusComment status = issueStatus("pl");
        status.add("praca");
        status.recordValidationRound(List.of(request("mvn", "verify")), List.of(failure(1, "boom")));
        status.finish(AgentStatusComment.Status.FAILED);

        assertThat(lastIssueUpdate())
                .startsWith("## 🤖 " + BotLanguages.text("pl", "notice.codingAgent.status.title", "AI Agent"))
                .contains("❌ " + BotLanguages.text("pl", "notice.codingAgent.status.failed"))
                .contains(BotLanguages.text("pl", "notice.codingAgent.status.unresolvedValidation"))
                .contains(BotLanguages.text("pl", "notice.codingAgent.exitCode", "1"))
                .doesNotContain("Validation errors")
                .doesNotContain("Elapsed");
    }

    private AgentStatusComment issueStatus(String language) {
        return new AgentStatusComment(client, "o", "r", 7L, false, language, clock);
    }

    private String lastIssueUpdate() {
        String body = lastIssueUpdateOrNull();
        assertThat(body).as("an edit of the status comment").isNotNull();
        return body;
    }

    private String lastIssueUpdateOrNull() {
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        try {
            verify(client, org.mockito.Mockito.atLeastOnce())
                    .updateIssueComment(eq("o"), eq("r"), eq(7L), eq(ID), body.capture());
        } catch (AssertionError none) {
            return null;
        }
        return body.getValue();
    }

    private static ImplementationPlan.ToolRequest request(String tool, String... args) {
        return ImplementationPlan.ToolRequest.builder().tool(tool).args(List.of(args)).build();
    }

    private static ToolResult failure(int exitCode, String output) {
        return new ToolResult(false, exitCode, output, "");
    }

    /** A clock the test moves forward. */
    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
