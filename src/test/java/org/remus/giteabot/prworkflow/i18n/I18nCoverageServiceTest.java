package org.remus.giteabot.prworkflow.i18n;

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
import org.remus.giteabot.systemsettings.entity.SystemPrompt;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.remus.giteabot.config.BotLanguages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class I18nCoverageServiceTest {

    private RepositoryApiClient repoClient;
    private RepositoryPlatform platform;
    private WorkspaceService workspaceService;
    private final Workspace managedWorkspace = Mockito.mock(Workspace.class);
    private I18nCoverageAgent agent;
    private I18nCoverageService service;

    @BeforeEach
    void setUp() {
        repoClient = mock(RepositoryApiClient.class);
        platform = TestPlatforms.of(repoClient);
        workspaceService = mock(WorkspaceService.class);
        agent = mock(I18nCoverageAgent.class);
        AiClient aiClient = mock(AiClient.class);
        SystemPrompt systemPrompt = new SystemPrompt();
        service = new I18nCoverageService(platform, aiClient, systemPrompt, workspaceService, agent,
                mock(WorkflowToolSurfaceFactory.class));
    }

    private I18nCoverageService.Request request(WebhookPayload payload, SuiteLifecycleMode mode) {
        PrWorkflowContext ctx = new PrWorkflowContext(new Bot(),
                payload, 1L, (n, l) -> { }, () -> false);
        return new I18nCoverageService.Request(ctx, GlobSet.of(List.of("i18n/*.properties", "i18n/*.json")),
                "en", mode, null);
    }

    private WebhookPayload payloadWithHead(String ref) {
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.Repository repo = new WebhookPayload.Repository();
        repo.setName("my-repo");
        WebhookPayload.Owner owner = new WebhookPayload.Owner();
        owner.setLogin("acme");
        repo.setOwner(owner);
        payload.setRepository(repo);
        WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
        pr.setNumber(42L);
        if (ref != null) {
            WebhookPayload.Head head = new WebhookPayload.Head();
            head.setRef(ref);
            pr.setHead(head);
        }
        payload.setPullRequest(pr);
        return payload;
    }

    @Test
    void missingHeadRef_andApiCannotResolve_skipsWithoutCloning() {
        when(repoClient.getPullRequestDetails("acme", "my-repo", 42L)).thenReturn(Optional.empty());

        I18nCoverageService.Result result = service.run(
                request(payloadWithHead(null), SuiteLifecycleMode.COMMIT_TO_PR));

        assertThat(result.status()).isEqualTo(I18nCoverageService.Result.Status.SKIPPED);
        verify(workspaceService, never()).prepareWorkspace(
                any(RepositoryPlatform.class), anyString(), anyString(), anyString(), anyLong());
        verify(workspaceService, never()).preparePullRequestWorkspace(
                any(RepositoryPlatform.class), anyString(), anyString(), anyString(), anyLong(),
                eq(PullRequestWorkspaceMode.PUSH_BACK));
        verify(repoClient, never()).getDefaultBranch(anyString(), anyString());
    }

    @Test
    void headRefInPayload_isUsedForClone() {
        when(workspaceService.preparePullRequestWorkspace(
                eq(platform), anyString(), anyString(), anyString(), anyLong(),
                eq(PullRequestWorkspaceMode.PUSH_BACK)))
                .thenReturn(WorkspaceResult.failure("stop here"));

        service.run(request(payloadWithHead("feature/login"), SuiteLifecycleMode.COMMIT_TO_PR));

        ArgumentCaptor<String> branch = ArgumentCaptor.forClass(String.class);
        verify(workspaceService).preparePullRequestWorkspace(
                eq(platform), eq("acme"), eq("my-repo"), branch.capture(), eq(42L),
                eq(PullRequestWorkspaceMode.PUSH_BACK));
        assertThat(branch.getValue()).isEqualTo("feature/login");
    }

    @Test
    void noCoverageGaps_succeedsWithoutInvokingAgentOrCommitting(@TempDir Path ws) throws IOException {
        Files.createDirectories(ws.resolve("i18n"));
        Files.writeString(ws.resolve("i18n/messages_en.properties"), "a=1", StandardCharsets.UTF_8);
        Files.writeString(ws.resolve("i18n/messages_de.properties"), "a=1", StandardCharsets.UTF_8);
        when(workspaceService.preparePullRequestWorkspace(
                eq(platform), anyString(), anyString(), anyString(), anyLong(),
                eq(PullRequestWorkspaceMode.PUSH_BACK)))
                .thenReturn(WorkspaceResult.success(managedWorkspace));
        when(managedWorkspace.path()).thenReturn(ws);

        I18nCoverageService.Result result = service.run(
                request(payloadWithHead("feature/x"), SuiteLifecycleMode.COMMIT_TO_PR));

        assertThat(result.status()).isEqualTo(I18nCoverageService.Result.Status.SUCCESS);
        verify(agent, never()).generate(any(), any(), any(), anyString(), any(), any(), anyString());
        verify(managedWorkspace, never()).commitAndPush(anyString(), anyString(), anyBoolean());
        verify(managedWorkspace).close();
    }

    @Test
    void emptyIncludePatterns_skips() {
        PrWorkflowContext ctx = new PrWorkflowContext(new Bot(),
                payloadWithHead("feature/x"), 1L, (n, l) -> { }, () -> false);
        I18nCoverageService.Request req = new I18nCoverageService.Request(
                ctx, GlobSet.of(List.of()), "en", SuiteLifecycleMode.COMMIT_TO_PR, null);

        I18nCoverageService.Result result = service.run(req);

        assertThat(result.status()).isEqualTo(I18nCoverageService.Result.Status.SKIPPED);
        verify(workspaceService, never()).prepareWorkspace(
                any(RepositoryPlatform.class), anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    void offerAsPr_onAuthoritativeFork_failsBeforePreparingWorkspace() {
        when(workspaceService.isAuthoritativePullRequestFromFork(
                repoClient, "acme", "my-repo", "main", 42L)).thenReturn(true);

        I18nCoverageService.Result result = service.run(
                request(payloadWithHead("main"), SuiteLifecycleMode.OFFER_AS_PR));

        assertThat(result.status()).isEqualTo(I18nCoverageService.Result.Status.FAILED);
        verify(workspaceService, never()).prepareWorkspace(any(), anyString(), anyString(), anyString(), anyLong());
        verify(managedWorkspace, never()).commitAndPush(anyString(), anyString(), anyBoolean());
    }

    @Test
    void offerAsPr_followUpCreationFailure_isWorkflowFailure(@TempDir Path workspace) throws Exception {
        Files.createDirectories(workspace.resolve("i18n"));
        Files.writeString(workspace.resolve("i18n/messages_en.properties"), "a=1\nb=2");
        Files.writeString(workspace.resolve("i18n/messages_de.properties"), "a=1");
        when(workspaceService.prepareWorkspace(
                platform, "acme", "my-repo", "feature/i18n", 42L))
                .thenReturn(WorkspaceResult.success(managedWorkspace));
        when(managedWorkspace.path()).thenReturn(workspace);
        when(repoClient.getPullRequestDiff("acme", "my-repo", 42L)).thenReturn("diff");
        when(agent.generate(any(), any(), any(), anyString(), any(), any(), anyString())).thenAnswer(invocation -> {
                    I18nCoverageToolContext toolContext = invocation.getArgument(2);
                    Files.writeString(workspace.resolve("i18n/messages_de.properties"), "a=1\nb=2");
                    toolContext.recordUpdated("i18n/messages_de.properties");
                    return new I18nCoverageAgent.Result(1, "updated", false);
                });
        when(managedWorkspace.listChangedFiles())
                .thenReturn(List.of("i18n/messages_de.properties"));
        when(managedWorkspace.commitAndPush(anyString(), anyString(), eq(true))).thenReturn(true);
        when(repoClient.createPullRequest(eq("acme"), eq("my-repo"), anyString(), anyString(),
                anyString(), eq("feature/i18n"))).thenReturn(null);

        I18nCoverageService.Result result = service.run(
                request(payloadWithHead("feature/i18n"), SuiteLifecycleMode.OFFER_AS_PR));

        assertThat(result.status()).isEqualTo(I18nCoverageService.Result.Status.FAILED);
        assertThat(result.summary()).contains("follow-up PR creation failed");
    }

    /**
     * Regression: the kickoff message MUST embed the current on-disk content of
     * both the baseline file and each affected member file. Because
     * {@code i18n-write} overwrites the whole file, the agent needs to see the
     * already-translated keys to preserve them — otherwise it reconstructs the
     * file from the missing-key list alone and drops every existing translation,
     * which looks like it is deleting keys present in the baseline.
     */
    @Test
    void kickoffMessage_embedsBaselineAndMemberFileContent(@TempDir Path ws) throws IOException {
        Files.createDirectories(ws.resolve("i18n"));
        Files.writeString(ws.resolve("i18n/messages_en.properties"),
                "greeting=Hello\nfarewell=Bye\nnew.key=Added", StandardCharsets.UTF_8);
        // German file already has translations that must survive the overwrite,
        // and is only missing new.key.
        Files.writeString(ws.resolve("i18n/messages_de.properties"),
                "greeting=Hallo\nfarewell=Tschuess", StandardCharsets.UTF_8);

        I18nCoverageDetector.Report report =
                I18nCoverageDetector.detect(ws, GlobSet.of(List.of("i18n/*.properties")), "en");
        assertThat(report.hasGaps()).isTrue();

        String kickoff = service.buildKickoffMessage(ws,
                request(payloadWithHead("feature/x"), SuiteLifecycleMode.COMMIT_TO_PR),
                "PR title", null, "diff --git a/x b/x", report);

        // The existing German translations must be present in the prompt so the
        // agent keeps them when it rewrites the file.
        assertThat(kickoff).contains("greeting=Hallo");
        assertThat(kickoff).contains("farewell=Tschuess");
        // The baseline content (source of truth for the value to translate) too.
        assertThat(kickoff).contains("new.key=Added");
        // And the missing key is flagged.
        assertThat(kickoff).contains("new.key");
    }

    /**
     * Regression for #633: an AI call that fails (after the provider retries) must fail the
     * workflow with a failure comment, not end it as "No translation changes applied".
     */
    @Test
    void aiFailure_failsTheWorkflowInsteadOfReportingNoChanges(@TempDir Path ws) throws IOException {
        Files.createDirectories(ws.resolve("i18n"));
        Files.writeString(ws.resolve("i18n/messages_en.properties"), "a=1\nb=2", StandardCharsets.UTF_8);
        Files.writeString(ws.resolve("i18n/messages_de.properties"), "a=1", StandardCharsets.UTF_8);
        when(workspaceService.preparePullRequestWorkspace(
                eq(platform), anyString(), anyString(), anyString(), anyLong(),
                eq(PullRequestWorkspaceMode.PUSH_BACK)))
                .thenReturn(WorkspaceResult.success(managedWorkspace));
        when(managedWorkspace.path()).thenReturn(ws);
        AiClient failingAi = mock(AiClient.class);
        when(failingAi.chat(anyList(), anyString(), eq(List.of()), anyString(), ArgumentMatchers.anyInt()))
                .thenThrow(new IllegalStateException("OpenRouter request failed (HTTP 429)"));
        I18nCoverageService realAgentService = new I18nCoverageService(platform, failingAi, new SystemPrompt(),
                workspaceService, new I18nCoverageAgent(new ToolCatalog(new AgentConfigProperties()),
                        mock(I18nToolExecutor.class), new AgentConfigProperties()),
                mock(WorkflowToolSurfaceFactory.class));

        I18nCoverageService.Result result = realAgentService.run(
                request(payloadWithHead("feature/x"), SuiteLifecycleMode.COMMIT_TO_PR));

        assertThat(result.status()).isEqualTo(I18nCoverageService.Result.Status.FAILED);
        assertThat(result.summary()).isEqualTo("OpenRouter request failed (HTTP 429)");
        verify(repoClient).postPullRequestComment(eq("acme"), eq("my-repo"), eq(42L),
                contains("unexpected error: OpenRouter request failed (HTTP 429)"));
        verify(repoClient, never()).postReviewComment(anyString(), anyString(), anyLong(), anyString());
        verify(managedWorkspace, never()).commitAndPush(anyString(), anyString(), anyBoolean());
    }

    @Test
    void postsItsCommentsInTheBotsLanguage() {
        Bot bot = new Bot();
        bot.setLanguage("pl");
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        repository.setName("my-repo");
        WebhookPayload.Owner owner = new WebhookPayload.Owner();
        owner.setLogin("acme");
        repository.setOwner(owner);
        payload.setRepository(repository);
        WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
        pr.setNumber(42L);
        payload.setPullRequest(pr);
        PrWorkflowContext ctx = new PrWorkflowContext(bot, payload, 1L, (n, l) -> { }, () -> false);

        I18nCoverageService.Result result = service.run(new I18nCoverageService.Request(
                ctx, GlobSet.of(List.of()), null, SuiteLifecycleMode.COMMIT_TO_PR, null));

        assertThat(result.summary()).isEqualTo("No include patterns configured");
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(repoClient).postPullRequestComment(eq("acme"), eq("my-repo"), eq(42L), body.capture());
        assertThat(body.getValue())
                .contains(BotLanguages.text("pl", "prWorkflow.i18nCoverage.title"))
                .contains(BotLanguages.text("pl", "prWorkflow.i18nCoverage.noPatterns"))
                .doesNotContain("Skipped for", "nothing is in scope");
    }
}
