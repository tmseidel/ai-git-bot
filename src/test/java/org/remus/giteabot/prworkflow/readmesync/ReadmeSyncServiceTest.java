package org.remus.giteabot.prworkflow.readmesync;

import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.util.GlobSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.agent.validation.model.PullRequestWorkspaceMode;
import org.remus.giteabot.agent.validation.model.WorkspaceResult;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.prworkflow.WorkflowToolSurfaceFactory;
import org.remus.giteabot.prworkflow.e2e.model.SuiteLifecycleMode;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.repository.TestPlatforms;
import org.remus.giteabot.repository.model.PullRequestDetails;
import org.remus.giteabot.systemsettings.entity.SystemPrompt;

import java.util.List;
import java.util.Optional;
import java.nio.file.Files;
import java.nio.file.Path;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.config.model.LocalizedText;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Focuses on head-branch resolution safety: this workflow writes and pushes to
 * the resolved branch, so it must never fall back to the repository default
 * branch when the PR head ref is missing from the webhook payload (notably for
 * {@code issue_comment}-style events behind the {@code @bot regenerate-readme}
 * slash command).
 */
class ReadmeSyncServiceTest {

    private RepositoryApiClient repoClient;
    private RepositoryPlatform platform;
    private WorkspaceService workspaceService;
    private final Workspace managedWorkspace = Mockito.mock(Workspace.class);
    private ReadmeSyncAgent agent;
    private ReadmeSyncService service;

    @BeforeEach
    void setUp() {
        repoClient = mock(RepositoryApiClient.class);
        platform = TestPlatforms.of(repoClient);
        workspaceService = mock(WorkspaceService.class);
        agent = mock(ReadmeSyncAgent.class);
        AiClient aiClient = mock(AiClient.class);
        SystemPrompt systemPrompt = new SystemPrompt();
        service = new ReadmeSyncService(platform, aiClient, systemPrompt, workspaceService, agent,
                mock(WorkflowToolSurfaceFactory.class));

        when(repoClient.getPullRequestDiff(anyString(), anyString(), anyLong()))
                .thenReturn("diff --git a/x b/x\n+change");
    }

    private ReadmeSyncService.Request request(WebhookPayload payload, SuiteLifecycleMode mode) {
        PrWorkflowContext ctx = new PrWorkflowContext(new Bot(),
                payload, 1L, (n, l) -> { }, () -> false);
        return new ReadmeSyncService.Request(ctx, GlobSet.of(List.of("README.md")), mode, null);
    }

    /** issue_comment-style payload: repo + PR number present, but no head ref. */
    private WebhookPayload payloadWithoutHeadRef() {
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.Repository repo = new WebhookPayload.Repository();
        repo.setName("my-repo");
        WebhookPayload.Owner owner = new WebhookPayload.Owner();
        owner.setLogin("acme");
        repo.setOwner(owner);
        payload.setRepository(repo);
        WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
        pr.setNumber(42L);
        payload.setPullRequest(pr); // no head block
        return payload;
    }

    @Test
    void missingHeadRef_andApiCannotResolve_skipsWithoutCommitting() {
        when(repoClient.getPullRequestDetails("acme", "my-repo", 42L)).thenReturn(Optional.empty());

        ReadmeSyncService.Result result = service.run(
                request(payloadWithoutHeadRef(), SuiteLifecycleMode.COMMIT_TO_PR));

        assertThat(result.status()).isEqualTo(ReadmeSyncService.Result.Status.SKIPPED);
        // The critical guarantee: no clone and no push to any (default) branch.
        verify(workspaceService, never()).prepareWorkspace(
                any(RepositoryPlatform.class), anyString(), anyString(), anyString(), anyLong());
        verify(workspaceService, never()).preparePullRequestWorkspace(
                any(RepositoryPlatform.class), anyString(), anyString(), anyString(), anyLong(),
                eq(PullRequestWorkspaceMode.PUSH_BACK));
        verify(managedWorkspace, never()).commitAndPush(anyString(), anyString(), anyBoolean());
        // And it must never substitute the default branch.
        verify(repoClient, never()).getDefaultBranch(anyString(), anyString());
    }

    @Test
    void missingHeadRef_butApiResolvesIt_clonesThatBranch() {
        when(repoClient.getPullRequestDetails("acme", "my-repo", 42L))
                .thenReturn(Optional.of(new PullRequestDetails(null, null, null, "feature/login", null, null, null)));
        // Fail the workspace prep so the run stops right after resolution — we only
        // assert which branch it tried to clone.
        when(workspaceService.preparePullRequestWorkspace(
                eq(platform), anyString(), anyString(), anyString(), anyLong(),
                eq(PullRequestWorkspaceMode.PUSH_BACK)))
                .thenReturn(WorkspaceResult.failure("stop here"));

        service.run(request(payloadWithoutHeadRef(), SuiteLifecycleMode.COMMIT_TO_PR));

        ArgumentCaptor<String> branch = ArgumentCaptor.forClass(String.class);
        verify(workspaceService).preparePullRequestWorkspace(
                eq(platform), eq("acme"), eq("my-repo"), branch.capture(), eq(42L),
                eq(PullRequestWorkspaceMode.PUSH_BACK));
        assertThat(branch.getValue()).isEqualTo("feature/login");
        verify(repoClient, never()).getDefaultBranch(anyString(), anyString());
    }

    @Test
    void headRefInPayload_isUsedWithoutApiCall() {
        WebhookPayload payload = payloadWithoutHeadRef();
        WebhookPayload.Head head = new WebhookPayload.Head();
        head.setRef("feature/from-payload");
        payload.getPullRequest().setHead(head);
        when(workspaceService.preparePullRequestWorkspace(
                eq(platform), anyString(), anyString(), anyString(), anyLong(),
                eq(PullRequestWorkspaceMode.PUSH_BACK)))
                .thenReturn(WorkspaceResult.failure("stop here"));

        service.run(request(payload, SuiteLifecycleMode.COMMIT_TO_PR));

        ArgumentCaptor<String> branch = ArgumentCaptor.forClass(String.class);
        verify(workspaceService).preparePullRequestWorkspace(
                eq(platform), eq("acme"), eq("my-repo"), branch.capture(), eq(42L),
                eq(PullRequestWorkspaceMode.PUSH_BACK));
        assertThat(branch.getValue()).isEqualTo("feature/from-payload");
        verify(repoClient, never()).getPullRequestDetails(anyString(), anyString(), anyLong());
    }

    @Test
    void offerAsPr_onAuthoritativeFork_failsBeforePreparingWorkspace() {
        WebhookPayload payload = payloadWithoutHeadRef();
        WebhookPayload.Head head = new WebhookPayload.Head();
        head.setRef("main");
        payload.getPullRequest().setHead(head);
        when(workspaceService.isAuthoritativePullRequestFromFork(
                repoClient, "acme", "my-repo", "main", 42L)).thenReturn(true);

        ReadmeSyncService.Result result = service.run(
                request(payload, SuiteLifecycleMode.OFFER_AS_PR));

        assertThat(result.status()).isEqualTo(ReadmeSyncService.Result.Status.FAILED);
        verify(workspaceService, never()).prepareWorkspace(any(), anyString(), anyString(), anyString(), anyLong());
        verify(managedWorkspace, never()).commitAndPush(anyString(), anyString(), anyBoolean());
    }

    @Test
    void offerAsPr_followUpCreationFailure_isWorkflowFailure(@TempDir Path workspace) throws Exception {
        when(repoClient.isPullRequestOpen("acme", "my-repo", 42L)).thenReturn(true);
        Files.writeString(workspace.resolve("README.md"), "before");
        WebhookPayload payload = payloadWithoutHeadRef();
        WebhookPayload.Head head = new WebhookPayload.Head();
        head.setRef("feature/docs");
        payload.getPullRequest().setHead(head);
        when(workspaceService.prepareWorkspace(
                platform, "acme", "my-repo", "feature/docs", 42L))
                .thenReturn(WorkspaceResult.success(managedWorkspace));
        when(managedWorkspace.path()).thenReturn(workspace);
        when(agent.write(any(), any(), any(), anyString(), any()))
                .thenAnswer(invocation -> {
                    ReadmeSyncToolContext toolContext = invocation.getArgument(2);
                    Files.writeString(workspace.resolve("README.md"), "after");
                    toolContext.recordUpdated("README.md");
                    return new ReadmeSyncAgent.Result(1, "updated", false);
                });
        when(managedWorkspace.listChangedFiles()).thenReturn(List.of("README.md"));
        when(managedWorkspace.commitAndPush(anyString(), anyString(), eq(true), any(Runnable.class))).thenReturn(true);
        when(repoClient.createPullRequest(eq("acme"), eq("my-repo"), anyString(), anyString(),
                anyString(), eq("feature/docs"))).thenReturn(null);

        ReadmeSyncService.Result result = service.run(
                request(payload, SuiteLifecycleMode.OFFER_AS_PR));

        assertThat(result.status()).isEqualTo(ReadmeSyncService.Result.Status.FAILED);
        assertThat(result.summary()).contains("follow-up PR creation failed");
    }

    /**
     * Regression for #633: an AI call that fails (after the provider retries) must fail the
     * workflow with a failure comment, not end it as "No documentation changes needed".
     */
    @Test
    void aiFailure_failsTheWorkflowInsteadOfReportingNoChanges(@TempDir Path workspace) throws Exception {
        Files.writeString(workspace.resolve("README.md"), "before");
        WebhookPayload payload = payloadWithoutHeadRef();
        WebhookPayload.Head head = new WebhookPayload.Head();
        head.setRef("feature/docs");
        payload.getPullRequest().setHead(head);
        when(workspaceService.preparePullRequestWorkspace(platform, "acme", "my-repo", "feature/docs", 42L,
                PullRequestWorkspaceMode.PUSH_BACK)).thenReturn(WorkspaceResult.success(managedWorkspace));
        when(managedWorkspace.path()).thenReturn(workspace);
        AiClient failingAi = mock(AiClient.class);
        when(failingAi.chat(anyList(), anyString(), eq(List.of()), anyString(), anyInt()))
                .thenThrow(new IllegalStateException("OpenRouter request failed (HTTP 429)"));
        ReadmeSyncService realAgentService = new ReadmeSyncService(platform, failingAi, new SystemPrompt(),
                workspaceService, new ReadmeSyncAgent(new ToolCatalog(new AgentConfigProperties()),
                        mock(ReadmeSyncToolExecutor.class), new AgentConfigProperties()),
                mock(WorkflowToolSurfaceFactory.class));

        ReadmeSyncService.Result result = realAgentService.run(request(payload, SuiteLifecycleMode.COMMIT_TO_PR));

        assertThat(result.status()).isEqualTo(ReadmeSyncService.Result.Status.FAILED);
        assertThat(result.summary()).isEqualTo("OpenRouter request failed (HTTP 429)");
        verify(repoClient).postPullRequestComment(eq("acme"), eq("my-repo"), eq(42L),
                contains("unexpected error: OpenRouter request failed (HTTP 429)"));
        verify(repoClient, never()).postReviewComment(anyString(), anyString(), anyLong(), anyString());
        verify(managedWorkspace, never()).commitAndPush(anyString(), anyString(), anyBoolean(), any(Runnable.class));
    }

    /**
     * Regression for the Gitea reviewer sidebar: a workflow without a formal decision must not
     * post a {@code COMMENT} review, because Gitea keeps showing the bot's latest review — and
     * hides an earlier approve/request-changes from a decision workflow.
     */
    @Test
    void noChanges_postsTheCompletionAsAPlainCommentNotAReview(@TempDir Path workspace) throws Exception {
        Files.writeString(workspace.resolve("README.md"), "before");
        WebhookPayload payload = payloadWithoutHeadRef();
        WebhookPayload.Head head = new WebhookPayload.Head();
        head.setRef("feature/docs");
        payload.getPullRequest().setHead(head);
        when(workspaceService.preparePullRequestWorkspace(platform, "acme", "my-repo", "feature/docs", 42L,
                PullRequestWorkspaceMode.PUSH_BACK)).thenReturn(WorkspaceResult.success(managedWorkspace));
        when(managedWorkspace.path()).thenReturn(workspace);
        when(agent.write(any(), any(), any(), anyString(), any()))
                .thenReturn(new ReadmeSyncAgent.Result(0, "no documentation changes needed", false));

        ReadmeSyncService.Result result = service.run(request(payload, SuiteLifecycleMode.COMMIT_TO_PR));

        assertThat(result.status()).isEqualTo(ReadmeSyncService.Result.Status.SUCCESS);
        assertThat(result.summary()).isEqualTo("No documentation changes needed");
        verify(repoClient).postPullRequestComment(eq("acme"), eq("my-repo"), eq(42L),
                contains("No documentation changes were needed for **PR #42**"));
        verify(repoClient, never()).postReviewComment(anyString(), anyString(), anyLong(), anyString());
        verify(managedWorkspace, never()).commitAndPush(anyString(), anyString(), anyBoolean(), any(Runnable.class));
    }

    @Test
    void postsItsCommentsInTheBotsLanguage() {
        Bot bot = new Bot();
        bot.setLanguage("pl");
        PrWorkflowContext ctx = new PrWorkflowContext(bot, payloadWithoutHeadRef(), 1L, (n, l) -> { }, () -> false);

        ReadmeSyncService.Result result = service.run(
                new ReadmeSyncService.Request(ctx, GlobSet.of(List.of()), SuiteLifecycleMode.COMMIT_TO_PR, null));

        assertThat(result.summary()).isEqualTo("No include patterns configured");
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(repoClient).postPullRequestComment(eq("acme"), eq("my-repo"), eq(42L), body.capture());
        assertThat(body.getValue())
                .contains(BotLanguages.text("pl", "prWorkflow.common.skippedFor", "**PR #42**",
                        BotLanguages.text("pl", "prWorkflow.readmeSync.noPatterns")))
                .doesNotContain("Skipped for", "nothing is in scope");
    }

    @Test
    void aFailedResultPostsItsReasonInTheBotsLanguageAndKeepsTheEnglishSummary() {
        ReadmeSyncService.Result result = ReadmeSyncService.Result.failed(
                LocalizedText.of("prWorkflow.common.pushFailed"));

        assertThat(result.summary()).isEqualTo("git commit/push failed");
        assertThat(result.posted("pl")).isEqualTo(BotLanguages.text("pl", "prWorkflow.common.pushFailed"));
        assertThat(ReadmeSyncService.Result.failed("plain").posted("pl")).isEqualTo("plain");
    }
}
