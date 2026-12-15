package org.remus.giteabot.prworkflow.unittest;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.agent.validation.model.PullRequestWorkspaceMode;
import org.remus.giteabot.agent.validation.model.WorkspaceResult;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.prworkflow.WorkflowToolSurfaceFactory;
import org.remus.giteabot.prworkflow.e2e.model.SuiteLifecycleMode;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.prworkflow.unittest.agents.UnitTestAuthorAgent;
import org.remus.giteabot.prworkflow.unittest.coverage.CoverageResult;
import org.remus.giteabot.prworkflow.unittest.entity.UnitTestSuite;
import org.remus.giteabot.prworkflow.unittest.model.UnitTestFramework;
import org.remus.giteabot.prworkflow.unittest.runner.UnitTestOutcome;
import org.remus.giteabot.prworkflow.unittest.runner.UnitTestRunner;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.repository.TestPlatforms;
import org.remus.giteabot.systemsettings.entity.SystemPrompt;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.remus.giteabot.config.BotLanguages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.remus.giteabot.event.WebhookPayloads.pullRequestPayload;

@ExtendWith(MockitoExtension.class)
class UnitTestServiceTest {

    @Mock private RepositoryApiClient repositoryClient;
    @Mock private AiClient aiClient;
    @Mock private SystemPrompt systemPrompt;
    @Mock private WorkspaceService workspaceService;
    private final Workspace managedWorkspace = Mockito.mock(Workspace.class);
    @Mock private FrameworkDetector frameworkDetector;
    @Mock private UnitTestAuthorAgent authorAgent;
    @Mock private UnitTestRunner runner;
    @Mock private UnitTestSuiteRepository suiteRepository;
    @Mock private WorkflowToolSurfaceFactory surfaceFactory;
    private RepositoryPlatform platform;
    private UnitTestService service;

    @BeforeEach
    void setUp() {
        platform = TestPlatforms.of(repositoryClient);
        service = new UnitTestService(platform, aiClient, systemPrompt, workspaceService, frameworkDetector,
                authorAgent, runner, suiteRepository, surfaceFactory);
    }

    @Test
    void generate_passesPrNumberForForkSafeCheckoutFallback() {
        WebhookPayload payload = payload();
        PrWorkflowContext context = new PrWorkflowContext(
                new Bot(), payload, 1L, (name, log) -> { }, () -> false);
        UnitTestService.Request request = new UnitTestService.Request(
                context, null, 1, 1, SuiteLifecycleMode.EPHEMERAL);
        when(repositoryClient.getPullRequestDiff("acme", "repo", 42L)).thenReturn("diff");
        when(workspaceService.prepareWorkspace(
                platform, "acme", "repo", "feature/test", 42L))
                .thenReturn(WorkspaceResult.failure("stop"));

        UnitTestService.Result result = service.generate(request);

        assertThat(result.status()).isEqualTo(UnitTestService.Result.Status.FAILED);
        verify(workspaceService).prepareWorkspace(
                platform, "acme", "repo", "feature/test", 42L);
    }

    @Test
    void commitToPr_usesWritablePullRequestWorkspace() {
        WebhookPayload payload = payload();
        PrWorkflowContext context = new PrWorkflowContext(
                new Bot(), payload, 1L, (name, log) -> { }, () -> false);
        UnitTestService.Request request = new UnitTestService.Request(
                context, null, 1, 1, SuiteLifecycleMode.COMMIT_TO_PR);
        when(repositoryClient.getPullRequestDiff("acme", "repo", 42L)).thenReturn("diff");
        when(workspaceService.preparePullRequestWorkspace(
                platform, "acme", "repo", "feature/test", 42L,
                PullRequestWorkspaceMode.PUSH_BACK))
                .thenReturn(WorkspaceResult.failure("stop"));

        UnitTestService.Result result = service.generate(request);

        assertThat(result.status()).isEqualTo(UnitTestService.Result.Status.FAILED);
        verify(workspaceService).preparePullRequestWorkspace(
                platform, "acme", "repo", "feature/test", 42L,
                PullRequestWorkspaceMode.PUSH_BACK);
    }

    @Test
    void commitToPr_pushFailure_isWorkflowFailureEvenWhenTestsPass(@TempDir Path workspace) {
        WebhookPayload payload = payload();
        PrWorkflowContext context = new PrWorkflowContext(
                new Bot(), payload, 1L, (name, log) -> { }, () -> false);
        UnitTestService.Request request = new UnitTestService.Request(
                context, UnitTestFramework.MAVEN, 1, 1, SuiteLifecycleMode.COMMIT_TO_PR);
        when(repositoryClient.getPullRequestDiff("acme", "repo", 42L)).thenReturn("diff");
        when(workspaceService.preparePullRequestWorkspace(
                platform, "acme", "repo", "feature/test", 42L,
                PullRequestWorkspaceMode.PUSH_BACK))
                .thenReturn(WorkspaceResult.success(managedWorkspace));
        when(managedWorkspace.path()).thenReturn(workspace);
        when(suiteRepository.save(any(UnitTestSuite.class))).thenAnswer(invocation -> {
            UnitTestSuite suite = invocation.getArgument(0);
            suite.setId(10L);
            return suite;
        });
        when(authorAgent.write(any(), any(), any(), anyString(), any()))
                .thenReturn(new UnitTestAuthorAgent.Result(1, "written", false));
        when(managedWorkspace.hasUncommittedChanges()).thenReturn(true);
        when(managedWorkspace.listChangedFiles())
                .thenReturn(List.of("src/test/java/GeneratedTest.java"));
        when(managedWorkspace.commitAndPush(eq("feature/test"), anyString(), eq(false))).thenReturn(false);
        when(runner.run(any())).thenReturn(UnitTestOutcome.passed(
                "all tests passed", 1, CoverageResult.unknown(), null));
        when(suiteRepository.findByIdWithCases(10L)).thenReturn(Optional.empty());

        UnitTestService.Result result = service.generate(request);

        assertThat(result.status()).isEqualTo(UnitTestService.Result.Status.FAILED);
        assertThat(result.summary()).contains("could not be committed");
        // maxTestCases (1) reaches the write tool as its file limit and the agent's kickoff.
        verify(authorAgent).write(any(), any(), argThat(toolContext -> toolContext.maxTestFiles() == 1),
                argThat(kickoff -> kickoff.contains("at most 1 test file(s)")), any());
    }

    @Test
    void parseChangedFiles_extractsPostImagePathsAndStripsBPrefix() {
        String diff = """
                diff --git a/src/main/java/Foo.java b/src/main/java/Foo.java
                index 111..222 100644
                --- a/src/main/java/Foo.java
                +++ b/src/main/java/Foo.java
                @@ -1 +1 @@
                -old
                +new
                diff --git a/README.md b/README.md
                --- a/README.md
                +++ b/README.md
                @@ -1 +1 @@
                +doc
                """;
        Set<String> files = UnitTestService.parseChangedFiles(diff);
        assertThat(files).containsExactly("src/main/java/Foo.java", "README.md");
    }

    @Test
    void parseChangedFiles_skipsDeletedFiles() {
        String diff = """
                diff --git a/Gone.java b/Gone.java
                --- a/Gone.java
                +++ /dev/null
                """;
        assertThat(UnitTestService.parseChangedFiles(diff)).isEmpty();
    }

    @Test
    void parseChangedFiles_handlesNullDiff() {
        assertThat(UnitTestService.parseChangedFiles(null)).isEmpty();
    }

    private static WebhookPayload payload() {
        WebhookPayload payload = pullRequestPayload("acme", "repo", 42L);
        WebhookPayload.Head head = new WebhookPayload.Head();
        head.setRef("feature/test");
        payload.getPullRequest().setHead(head);
        return payload;
    }

    @Test
    void postsItsCommentsInTheBotsLanguage() {
        Bot bot = new Bot();
        bot.setLanguage("pl");
        PrWorkflowContext context = new PrWorkflowContext(bot, payload(), 1L, (name, log) -> { }, () -> false);
        when(repositoryClient.getPullRequestDiff("acme", "repo", 42L)).thenReturn("");

        UnitTestService.Result result = service.generate(new UnitTestService.Request(
                context, null, 1, 1, SuiteLifecycleMode.EPHEMERAL));

        assertThat(result.summary()).isEqualTo("No diff");
        verify(repositoryClient).postPullRequestComment(eq("acme"), eq("repo"), eq(42L), argThat(body ->
                body.contains(BotLanguages.text("pl", "prWorkflow.unitTest.title"))
                        && body.contains(BotLanguages.text("pl", "prWorkflow.common.noDiff"))
                        && !body.contains("the pull request has no diff")));
    }
}
