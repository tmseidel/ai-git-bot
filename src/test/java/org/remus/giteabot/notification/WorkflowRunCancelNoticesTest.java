package org.remus.giteabot.notification;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.admin.BotService;
import org.remus.giteabot.admin.GitIntegrationService;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.ai.model.TriggerKind;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.workflowrun.entity.WorkflowRun;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WorkflowRunCancelNoticesTest {

    @Mock private GitIntegrationService gitIntegrationService;
    @Mock private RepositoryPlatformFactory repositoryPlatformFactory;
    @Mock private BotService botService;
    @Mock private RepositoryApiClient repositoryApiClient;

    private WorkflowRunCancelNotices notices;
    private GitIntegration integration;

    @BeforeEach
    void setUp() {
        notices = new WorkflowRunCancelNotices(gitIntegrationService, repositoryPlatformFactory, botService);
        integration = new GitIntegration();
    }

    @Test
    void pullRequestRun_getsTheNoticeOnItsPullRequest() {
        when(gitIntegrationService.findByName("gitea")).thenReturn(Optional.of(integration));
        when(repositoryPlatformFactory.getApiClient(integration)).thenReturn(repositoryApiClient);

        notices.post(run(TriggerKind.PULL_REQUEST, 7L));

        verify(repositoryApiClient).postPullRequestComment("o", "r", 7L, WorkflowRunCancelNotices.body(null));
        verify(repositoryApiClient, never()).postIssueComment(any(), any(), any(), any());
    }

    @Test
    void issueRun_getsTheNoticeOnItsIssue() {
        when(gitIntegrationService.findByName("gitea")).thenReturn(Optional.of(integration));
        when(repositoryPlatformFactory.getApiClient(integration)).thenReturn(repositoryApiClient);

        notices.post(run(TriggerKind.ISSUE, 12L));

        verify(repositoryApiClient).postIssueComment("o", "r", 12L, WorkflowRunCancelNotices.body(null));
        verify(repositoryApiClient, never()).postPullRequestComment(any(), any(), any(), any());
    }

    @Test
    void noticeIsWrittenInTheBotsResponseLanguage() {
        Bot bot = new Bot();
        bot.setLanguage("de");
        when(botService.findById(1L)).thenReturn(Optional.of(bot));
        when(gitIntegrationService.findByName("gitea")).thenReturn(Optional.of(integration));
        when(repositoryPlatformFactory.getApiClient(integration)).thenReturn(repositoryApiClient);

        notices.post(run(TriggerKind.ISSUE, 12L));

        verify(repositoryApiClient).postIssueComment(any(), any(), any(), org.mockito.ArgumentMatchers.argThat(
                body -> body.contains("AI Git Bot") && body.contains("abgebrochen")));
    }

    @Test
    void runWithoutCommentTarget_postsNothing() {
        notices.post(run(TriggerKind.ISSUE, null));

        verifyNoInteractions(gitIntegrationService, repositoryPlatformFactory, botService);
    }

    @Test
    void missingGitIntegration_postsNothingAndDoesNotThrow() {
        when(gitIntegrationService.findByName("gitea")).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> notices.post(run(TriggerKind.PULL_REQUEST, 7L)));

        verifyNoInteractions(repositoryPlatformFactory);
    }

    @Test
    void failingCommentApi_isSwallowed() {
        when(gitIntegrationService.findByName("gitea")).thenReturn(Optional.of(integration));
        when(repositoryPlatformFactory.getApiClient(integration)).thenReturn(repositoryApiClient);
        doThrow(new IllegalStateException("permission denied"))
                .when(repositoryApiClient).postIssueComment(any(), any(), any(), any());

        assertDoesNotThrow(() -> notices.post(run(TriggerKind.ISSUE, 12L)));
    }

    @Test
    void bodyCarriesTitleAndTextInTheRequestedLanguage() {
        assertTrue(WorkflowRunCancelNotices.body(null).contains("run cancelled"));
        assertTrue(WorkflowRunCancelNotices.body("pl").contains("uruchomienie anulowane"));
    }

    private static WorkflowRun run(TriggerKind kind, Long triggerNumber) {
        WorkflowRun run = new WorkflowRun();
        run.setId(42L);
        run.setBotId(1L);
        run.setWorkflowType("agentic-review");
        run.setGitIntegrationName("gitea");
        run.setRepoOwner("o");
        run.setRepoName("r");
        run.setTriggerKind(kind);
        run.setTriggerNumber(triggerNumber);
        return run;
    }
}
