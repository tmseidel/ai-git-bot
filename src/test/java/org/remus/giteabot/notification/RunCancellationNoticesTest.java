package org.remus.giteabot.notification;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.ai.AiAuditContext;
import org.remus.giteabot.ai.TestAuditRuns;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.repository.RepositoryApiClient;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The note a run an operator cancelled leaves on its pull request or issue (#764). */
class RunCancellationNoticesTest {

    private final RepositoryPlatformFactory platformFactory = mock(RepositoryPlatformFactory.class);
    private final RepositoryApiClient client = mock(RepositoryApiClient.class);
    private final RunCancellationNotices notices = new RunCancellationNotices(platformFactory);

    @AfterEach
    void clearContext() {
        AiAuditContext.clear();
    }

    @Test
    void tellsThePullRequestWhichRunWasCancelled() {
        Bot bot = new Bot();
        when(platformFactory.getApiClient(any())).thenReturn(client);
        TestAuditRuns.openCancellable(() -> true);

        notices.postForPullRequest(bot, "agentic-review", "owner", "repo", 7L);

        verify(client).postPullRequestComment("owner", "repo", 7L,
                "⏹️ Workflow run #1 (`agentic-review`) was cancelled by an operator; nothing further is published for it.");
        verify(client, never()).postIssueComment(any(), any(), any(), any());
    }

    @Test
    void tellsTheIssueInTheBotsLanguage() {
        Bot bot = new Bot();
        bot.setLanguage("de");
        when(platformFactory.getApiClient(any())).thenReturn(client);
        TestAuditRuns.openCancellable(() -> true);

        notices.postForIssue(bot, "issue-writer", "owner", "repo", 12L);

        verify(client).postIssueComment("owner", "repo", 12L,
                BotLanguages.text("de", RunCancellationNotices.KEY, "#1", "issue-writer"));
    }

    @Test
    void aFailingPostDoesNotFailTheRun() {
        when(platformFactory.getApiClient(any())).thenThrow(new IllegalStateException("no git integration"));

        notices.postForIssue(new Bot(), "issue-writer", "owner", "repo", 12L);
    }

    @Test
    void incompleteCoordinatesPostNothing() {
        notices.postForPullRequest(new Bot(), "agentic-review", "owner", null, 7L);

        verifyNoInteractions(platformFactory);
    }
}
