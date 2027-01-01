package org.remus.giteabot.admin;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.agent.session.AgentSessionService;
import org.remus.giteabot.agent.session.entity.AgentSession;
import org.remus.giteabot.agent.tools.ToolCatalog;
import org.remus.giteabot.agent.tools.ToolExecutionService;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.agent.validation.model.WorkspaceResult;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.TestAuditRuns;
import org.remus.giteabot.aiusage.AiUsageService;
import org.remus.giteabot.config.AgentConfigProperties;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.config.PromptService;
import org.remus.giteabot.config.ReviewChunkingProperties;
import org.remus.giteabot.config.ReviewConfigProperties;
import org.remus.giteabot.event.model.WebhookEventKind;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.eventhook.EventHookPublisher;
import org.remus.giteabot.eventhook.model.EventHookEventType;
import org.remus.giteabot.issueworkflow.IssueWorkflowOrchestrator;
import org.remus.giteabot.issueworkflow.IssueWorkflowRegistry;
import org.remus.giteabot.issueworkflow.coding.CodingIssueWorkflow;
import org.remus.giteabot.issueworkflow.writer.WriterIssueWorkflow;
import org.remus.giteabot.learning.feedback.FeedbackCommandHandler;
import org.remus.giteabot.learning.knowledge.LearningCommandHandler;
import org.remus.giteabot.mcp.McpOrchestrationService;
import org.remus.giteabot.mcp.McpToolCatalog;
import org.remus.giteabot.mcp.McpToolDefinition;
import org.remus.giteabot.notification.CommentAcknowledgement;
import org.remus.giteabot.notification.RunCancellationNotices;
import org.remus.giteabot.notification.WorkflowRetryNotices;
import org.remus.giteabot.prworkflow.PrWorkflowOrchestrator;
import org.remus.giteabot.prworkflow.agentreview.AgentReviewSlashCommandHandler;
import org.remus.giteabot.prworkflow.agentreview.AgentReviewWorkflow;
import org.remus.giteabot.prworkflow.config.WorkflowSelectionService;
import org.remus.giteabot.prworkflow.config.entity.WorkflowConfiguration;
import org.remus.giteabot.prworkflow.cveimpact.CveImpactSlashCommandHandler;
import org.remus.giteabot.prworkflow.e2e.E2eTestPrCloseHandler;
import org.remus.giteabot.prworkflow.e2e.E2eTestSlashCommandHandler;
import org.remus.giteabot.prworkflow.i18n.I18nCoverageSlashCommandHandler;
import org.remus.giteabot.prworkflow.maintenance.PrMaintenanceSlashCommandHandler;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.prworkflow.readmesync.ReadmeSyncSlashCommandHandler;
import org.remus.giteabot.prworkflow.review.CodeReviewService;
import org.remus.giteabot.prworkflow.review.CodeReviewServiceFactory;
import org.remus.giteabot.prworkflow.review.ReviewWorkflow;
import org.remus.giteabot.prworkflow.unittest.UnitTestSlashCommandHandler;
import org.remus.giteabot.repository.Reactions;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.repository.TestPlatforms;
import org.remus.giteabot.repository.model.CommentId;
import org.remus.giteabot.repository.model.IssueAuthor;
import org.remus.giteabot.repository.model.IssueDetails;
import org.remus.giteabot.repository.model.PullRequestCommentKind;
import org.remus.giteabot.repository.model.PullRequestDetails;
import org.remus.giteabot.repository.model.PullRequestState;
import org.remus.giteabot.repository.model.RepositoryUser;
import org.remus.giteabot.reviewquality.PrOutcomeService;
import org.remus.giteabot.session.SessionService;
import org.remus.giteabot.systemsettings.BotToolSelectionService;
import org.remus.giteabot.systemsettings.McpToolSelectionService;
import org.remus.giteabot.systemsettings.entity.McpConfiguration;
import org.remus.giteabot.systemsettings.entity.SystemPrompt;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Async;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BotWebhookServiceTest {

    /** Issue #12 opened by {@code tom}, the issue author several writer tests rely on. */
    private static final Optional<IssueDetails> ISSUE_BY_TOM =
            Optional.of(new IssueDetails(12L, null, null, null, null, new IssueAuthor(null, "tom", null)));

    @Mock private AiClientFactory aiClientFactory;
    @Mock private RepositoryPlatformFactory repositoryPlatformFactory;
    @Mock private PromptService promptService;
    @Mock private SessionService sessionService;
    @Mock private AgentConfigProperties agentConfig;
    @Mock private AgentSessionService agentSessionService;
    @Mock private ToolExecutionService toolExecutionService;
    @Mock private WorkspaceService workspaceService;
    @Mock private BotService botService;
    @Mock private McpOrchestrationService mcpOrchestrationService;
    @Mock private McpToolSelectionService mcpToolSelectionService;
    @Mock private BotToolSelectionService botToolSelectionService;
    @Mock private RepositoryApiClient repositoryApiClient;
    private RepositoryPlatform repositoryPlatform;
    @Mock private AiClient aiClient;
    @Mock private PrWorkflowOrchestrator prWorkflowOrchestrator;
    @Mock private CodeReviewServiceFactory codeReviewServiceFactory;
    @Mock private E2eTestPrCloseHandler e2eTestPrCloseHandler;
    @Mock private E2eTestSlashCommandHandler e2eTestSlashCommandHandler;
    @Mock private UnitTestSlashCommandHandler unitTestSlashCommandHandler;
    @Mock private AgentReviewSlashCommandHandler agentReviewSlashCommandHandler;
    @Mock private ReadmeSyncSlashCommandHandler readmeSyncSlashCommandHandler;
    @Mock private I18nCoverageSlashCommandHandler i18nCoverageSlashCommandHandler;
    @Mock private CveImpactSlashCommandHandler cveImpactSlashCommandHandler;
    @Mock private PrMaintenanceSlashCommandHandler prMaintenanceSlashCommandHandler;
    @Mock private WorkflowSelectionService workflowSelectionService;
    @Mock private FeedbackCommandHandler feedbackCommandHandler;
    @Mock private LearningCommandHandler learningCommandHandler;
    @Mock private ReviewChunkingProperties chunkingProperties;
    @Mock private EventHookPublisher eventHookPublisher;
    @Mock private WorkflowRetryNotices retryNotices;
    @Mock private RunCancellationNotices cancellationNotices;
    @Mock private CommentAcknowledgement commentAcknowledgement;
    @Mock private PrOutcomeService prOutcomeService;

    private BotWebhookService botWebhookService;
    private WorkflowConfiguration codingIssueConfiguration;
    private WorkflowConfiguration writerIssueConfiguration;
    private WorkflowConfiguration emptyPrConfiguration;

    @BeforeEach
    void setUp() {
        // Real catalog – classification taxonomy is no longer mocked through TES.
        ToolCatalog toolCatalog =
                new ToolCatalog(new AgentConfigProperties());
        // Real issue-workflow wiring: the webhook service now delegates to the
        // orchestrator, which resolves workflows from the bot's issue-assigned
        // configuration. Workflows and factory are real; the collaborators
        // underneath stay mocked.
        AgentServiceFactory agentServiceFactory = new AgentServiceFactory(aiClientFactory,
                repositoryPlatformFactory, promptService, agentConfig, agentSessionService,
                toolExecutionService, toolCatalog, workspaceService,
                mcpOrchestrationService, mcpToolSelectionService, botToolSelectionService, null, botService);
        IssueWorkflowRegistry issueWorkflowRegistry =
                new IssueWorkflowRegistry(List.of(
                        new CodingIssueWorkflow(agentServiceFactory),
                        new WriterIssueWorkflow(agentServiceFactory)));
        AiUsageService aiUsageService = mock(AiUsageService.class);
        lenient().when(aiUsageService.openRun(any(), any()))
                .thenAnswer(inv -> TestAuditRuns.openUnstored(inv.getArgument(0), inv.getArgument(1)));
        IssueWorkflowOrchestrator issueWorkflowOrchestrator =
                new IssueWorkflowOrchestrator(
                        issueWorkflowRegistry, workflowSelectionService, botService, eventHookPublisher,
                        retryNotices, commentAcknowledgement, new AiIntegrationConcurrencyLimiter(aiUsageService),
                        aiUsageService, cancellationNotices);
        botWebhookService = new BotWebhookService(repositoryPlatformFactory,
                agentSessionService, botService,
                prWorkflowOrchestrator, e2eTestPrCloseHandler,
                e2eTestSlashCommandHandler, unitTestSlashCommandHandler,
                agentReviewSlashCommandHandler, readmeSyncSlashCommandHandler,
                i18nCoverageSlashCommandHandler, cveImpactSlashCommandHandler,
                prMaintenanceSlashCommandHandler, feedbackCommandHandler, learningCommandHandler, workflowSelectionService,
                issueWorkflowOrchestrator, prOutcomeService);
        codingIssueConfiguration = namedConfiguration(101L, "coding-issue-cfg");
        writerIssueConfiguration = namedConfiguration(102L, "writer-issue-cfg");
        emptyPrConfiguration = namedConfiguration(103L, "empty-pr-cfg");
        lenient().when(workflowSelectionService.enabledWorkflowKeys(101L))
                .thenReturn(List.of("issue-coding"));
        lenient().when(workflowSelectionService.enabledWorkflowKeys(102L))
                .thenReturn(List.of("issue-writer"));
        lenient().when(workflowSelectionService.enabledWorkflowKeys(103L))
                .thenReturn(List.of());
        lenient().when(mcpOrchestrationService.discoverTools(any())).thenReturn(McpToolCatalog.empty());
        lenient().when(mcpToolSelectionService.filterCatalogForPrompt(any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(1));
        // Built-in tool whitelist: tests don't exercise the gating layer, so return
        // null (= unrestricted) to keep the historic test surface.
        lenient().when(botToolSelectionService.allowedBuiltinTools(any())).thenReturn(null);
        // Wire the orchestrator mock to delegate to a real ReviewWorkflow so
        // the existing sessionService/repositoryApiClient verifications still pass.
        lenient().when(chunkingProperties.getMaxDiffCharsPerChunk()).thenReturn(120_000);
        lenient().when(chunkingProperties.getMaxDiffChunks()).thenReturn(8);
        lenient().when(chunkingProperties.getRetryTruncatedChunkChars()).thenReturn(60_000);
        var reviewWorkflow = new ReviewWorkflow(
                codeReviewServiceFactory, repositoryPlatformFactory, workflowSelectionService,
                chunkingProperties);
        lenient().when(prWorkflowOrchestrator.run(
                        any(Bot.class), any(WebhookPayload.class), eq("review"), anyMap()))
                .thenAnswer(invocation -> {
                    Bot b = invocation.getArgument(0);
                    WebhookPayload p = invocation.getArgument(1);
                    @SuppressWarnings("unchecked")
                    Map<String, String> h = invocation.getArgument(3, Map.class);
                    var ctx = new PrWorkflowContext(
                            b, p, 1L, (name, log) -> { /* no-op */ }, () -> false, h);
                    return reviewWorkflow.run(ctx);
                });
        // M1: the CodeReviewService construction was extracted into
        // CodeReviewServiceFactory. Reproduce the legacy behaviour (real
        // CodeReviewService built from mocked AI/Git/session deps) here so
        // the existing handlePrComment routing tests
        // keep observing the same downstream side-effects on `sessionService`.
        lenient().when(codeReviewServiceFactory.create(any(Bot.class),
                        any(RepositoryApiClient.class), eq(120000), eq(8), eq(60000), any()))
                .thenAnswer(invocation -> {
                    Bot b = invocation.getArgument(0);
                    return new CodeReviewService(
                            repositoryApiClient, aiClient, sessionService,
                            repositoryPlatform::getUser, new ReviewConfigProperties(),
                            "system-prompt:" + b.getSystemPrompt().getId(),
                            b.getSystemPrompt().getReviewSystemPrompt(),
                            120000, 8, 60000, "", null);
                });
        // Step 7.2 — provide a real BudgetConfig so production code that reads
        // agentConfig.getBudget().getMaxTokensPerCall() does not NPE on the mock.
        AgentConfigProperties.BudgetConfig budget = new AgentConfigProperties.BudgetConfig();
        budget.setMaxTokensPerCall(4096);
        lenient().when(agentConfig.getBudget()).thenReturn(budget);
        lenient().when(agentConfig.getCritic()).thenReturn(new AgentConfigProperties.CriticConfig());
        lenient().when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repositoryApiClient);
        repositoryPlatform = Mockito.spy(TestPlatforms.of(repositoryApiClient));
        // The test bots are Gitea bots: issues and pull requests share one number sequence.
        lenient().doReturn(true).when(repositoryPlatform).sharesIssueAndPullRequestNumbers();
        lenient().when(repositoryPlatformFactory.getPlatform(any())).thenReturn(repositoryPlatform);
    }

    /**
     * Pins which {@link BotWebhookService} methods run off the webhook thread.
     * <p>
     * The webhook dispatcher and the internal dispatchers call these methods on the injected Spring proxy,
     * so the annotation position is behaviour, not decoration: an entry point without {@code @Async} blocks
     * the provider's HTTP response, which then times out and is redelivered. The dispatcher tests mock this
     * service, so they cannot see that mistake; this assertion reads the class itself.
     * <p>
     * The opposite drift — {@code @Async} landing on a method whose result the caller needs, such as
     * {@code tryHandleLearningCommand} — is caught for every class by
     * {@code ArchitectureTest#async_methods_return_void_or_a_future}.
     */
    @Test
    void theWebhookEntryPointsAreAllAsync() {
        List<Method> entryPoints = List.of(
                declaredMethod("reviewPullRequest", Bot.class, WebhookPayload.class, WebhookEventKind.class),
                declaredMethod("handlePrComment", Bot.class, WebhookPayload.class),
                declaredMethod("handleInlineComment", Bot.class, WebhookPayload.class),
                declaredMethod("handleReviewSubmitted", Bot.class, WebhookPayload.class),
                declaredMethod("handleIssueAssigned", Bot.class, WebhookPayload.class),
                declaredMethod("handleIssueCreated", Bot.class, WebhookPayload.class),
                declaredMethod("handleIssueComment", Bot.class, WebhookPayload.class));

        assertThat(entryPoints.stream()
                .filter(candidate -> !candidate.isAnnotationPresent(Async.class))
                .map(Method::getName)
                .toList())
                .as("entry points that would block the webhook request thread")
                .isEmpty();
    }

    private static Method declaredMethod(String name, Class<?>... parameters) {
        return Arrays.stream(BotWebhookService.class.getDeclaredMethods())
                .filter(candidate -> candidate.getName().equals(name))
                .filter(candidate -> Arrays.equals(candidate.getParameterTypes(), parameters))
                .findFirst()
                .orElseThrow(() -> new AssertionError("BotWebhookService." + name + " not found"));
    }

    @Test
    void isReviewAgainRequest_acceptsRepeatCodeReviewIntentFromAuthor() {
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
        pr.setUser(owner("tom"));
        payload.setPullRequest(pr);
        WebhookPayload.Comment comment = new WebhookPayload.Comment();
        comment.setUser(owner("tom"));
        comment.setBody("@ai_bot repeat the code-review");
        payload.setComment(comment);

        assertTrue(botWebhookService.isReviewAgainRequest(payload, "@ai_bot"));
    }

    @Test
    void isReviewAgainRequest_ignoresReviewKeywordInBotAlias() {
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.Comment comment = new WebhookPayload.Comment();
        comment.setBody("@AI_Review_Bot can you repeat that explanation?");
        payload.setComment(comment);

        assertFalse(botWebhookService.isReviewAgainRequest(payload, "@AI_Review_Bot"));
    }

    @Test
    void isReviewAgainRequest_usernameAliasNeedsReviewKeywordOutsideAlias() {
        // GitLab aliases are "@" + bot username; "review" inside the username no longer counts
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.Comment comment = new WebhookPayload.Comment();
        comment.setBody("@reviewbot again");
        payload.setComment(comment);

        assertFalse(botWebhookService.isReviewAgainRequest(payload, "@reviewbot"));

        comment.setBody("@reviewbot please review this again");
        assertTrue(botWebhookService.isReviewAgainRequest(payload, "@reviewbot"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "@ai_bot please review again",
            "@ai_bot - Review the Pull-Request again",
            "@ai_bot review the MR again",
            "@ai_bot please review the diff again",
            "@ai_bot can you re-review?",
            "@ai_bot rereview please",
            "@ai_bot re review please",
            "@ai_bot review the pull request again",
            "@ai_bot review the merge request again",
            "@ai_bot repeat the code-review",
            "@ai_bot repeat the code review",
            "@ai_bot repeat your review"})
    void isReviewAgainRequest_acceptsExplicitRequests(String body) {
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.Comment comment = new WebhookPayload.Comment();
        comment.setBody(body);
        payload.setComment(comment);

        assertTrue(botWebhookService.isReviewAgainRequest(payload, "@ai_bot"), body);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "@ai_bot can you explain that review comment again?",
            "@ai_bot the review flagged this again, why?",
            "@ai_bot please review the failing test again and fix it",
            "@ai_bot review this file",
            "@ai_bot repeat that explanation of the review",
            "@ai_bot what did the review say again?",
            "@ai_bot preview again",
            "@ai_bot reviewed again, still failing"})
    void isReviewAgainRequest_rejectsQuestionsThatOnlyMentionReviewAndAgain(String body) {
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.Comment comment = new WebhookPayload.Comment();
        comment.setBody(body);
        payload.setComment(comment);

        assertFalse(botWebhookService.isReviewAgainRequest(payload, "@ai_bot"), body);
    }

    @Test
    void hasAgentSession_onGitLab_doesNotTakeTheMergeRequestNumberForAnIssueNumber() {
        // An agent session for issue #12 and an unrelated, human-created merge request !12:
        // GitLab numbers issues and merge requests separately.
        Bot bot = createBot("bot", "ai_bot");
        doReturn(false).when(repositoryPlatform).sharesIssueAndPullRequestNumbers();
        WebhookPayload payload = prCommentPayloadForSessionLookup();
        when(agentSessionService.getSessionByPr("Test", "my-repo", 12L)).thenReturn(Optional.empty());

        assertFalse(botWebhookService.hasAgentSession(bot, payload));
        verify(agentSessionService, never()).getSessionByIssue(any(), any(), any());
    }

    @Test
    void hasAgentSession_onGitea_alsoMatchesBySharedIssueNumber() {
        Bot bot = createBot("bot", "ai_bot");
        WebhookPayload payload = prCommentPayloadForSessionLookup();
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.of(new AgentSession()));

        assertTrue(botWebhookService.hasAgentSession(bot, payload));
    }

    @Test
    void payloadFromSession_onGitLab_swapsTheIssueAndKeepsEveryOtherField() throws Exception {
        Bot bot = createBot("bot", "ai_bot");
        doReturn(false).when(repositoryPlatform).sharesIssueAndPullRequestNumbers();
        WebhookPayload payload = prCommentPayloadForSessionLookup();
        payload.setNumber(12L);
        payload.setComment(new WebhookPayload.Comment());
        payload.setReview(new WebhookPayload.Review());
        payload.setSender(owner("tom"));
        payload.setRequestedReviewer(owner("ai_bot"));
        payload.getIssue().setUser(owner("tom"));
        payload.getIssue().setPullRequest(new WebhookPayload.IssuePullRequest());
        AgentSession session = new AgentSession("Test", "my-repo", 5L, "session issue");

        WebhookPayload rewritten = botWebhookService.payloadFromSession(bot, payload, session);

        assertEquals(5L, rewritten.getIssue().getNumber());
        assertEquals("session issue", rewritten.getIssue().getTitle());
        assertSame(payload.getIssue().getUser(), rewritten.getIssue().getUser());
        assertSame(payload.getIssue().getPullRequest(), rewritten.getIssue().getPullRequest());
        for (Field field : WebhookPayload.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.getName().equals("issue")) {
                continue;
            }
            field.setAccessible(true);
            // A new WebhookPayload field must be set above, so this test proves it survives the rewrite
            assertNotNull(field.get(payload), "fixture leaves WebhookPayload." + field.getName() + " unset");
            assertSame(field.get(payload), field.get(rewritten), "WebhookPayload." + field.getName() + " was dropped");
        }
    }

    private WebhookPayload prCommentPayloadForSessionLookup() {
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        repository.setName("my-repo");
        repository.setOwner(owner("Test"));
        payload.setRepository(repository);
        WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
        pr.setNumber(12L);
        payload.setPullRequest(pr);
        WebhookPayload.Issue issue = new WebhookPayload.Issue();
        issue.setNumber(12L);
        payload.setIssue(issue);
        return payload;
    }

    // ---- handlePrComment routing tests ----

    @Test
    void writerBot_ignoresPullRequestReviewEvent() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);

        botWebhookService.reviewPullRequest(bot, new WebhookPayload(), WebhookEventKind.PR_OPENED);

        verify(aiClientFactory, never()).getClient(any());
        verify(repositoryPlatformFactory, never()).getApiClient(any());
    }

    @Test
    void writerBot_ignoresPullRequestClosedEvent() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);

        botWebhookService.handlePrClosed(bot, new WebhookPayload());

        verify(aiClientFactory, never()).getClient(any());
        verify(repositoryPlatformFactory, never()).getApiClient(any());
    }

    @Test
    void resolveConflictsComment_isHandledBeforeTheAgentSessionRouting() {
        Bot bot = createBot("bot", "claude_bot");
        WebhookPayload payload = buildPrCommentPayload("Test", "my-repo", 140L, 1055L,
                "@claude_bot resolve-conflicts");
        when(prMaintenanceSlashCommandHandler.tryHandle(bot, payload)).thenReturn(true);

        botWebhookService.handlePrComment(bot, payload);

        verify(prMaintenanceSlashCommandHandler).tryHandle(bot, payload);
        verify(agentSessionService, never()).getSessionByPr(any(), any(), any());
        verify(agentSessionService, never()).getSessionByIssue(any(), any(), any());
        verify(e2eTestSlashCommandHandler, never()).tryHandle(any(), any());
    }

    @Test
    void fixFindingComment_onAnAgentSessionPullRequest_neverReachesTheCodingSession() {
        Bot bot = createBot("bot", "claude_bot");
        WebhookPayload payload = buildPrCommentPayload("Test", "my-repo", 140L, 1055L,
                "@claude_bot fix O12-F3");
        lenient().when(agentSessionService.getSessionByPr(any(), any(), any()))
                .thenReturn(Optional.of(new AgentSession("Test", "my-repo", 140L, "Agent PR")));
        when(prMaintenanceSlashCommandHandler.tryHandle(bot, payload)).thenReturn(true);

        botWebhookService.handlePrComment(bot, payload);

        verify(prMaintenanceSlashCommandHandler).tryHandle(bot, payload);
        verify(agentSessionService, never()).getSessionByPr(any(), any(), any());
        verify(agentSessionService, never()).getSessionByIssue(any(), any(), any());
    }

    @Test
    void fixFindingComment_inAThreadOnTheChangedLines_isACommandAndNotAQuestion() {
        Bot bot = createBot("bot", "claude_bot");
        WebhookPayload payload = buildPrCommentPayload("Test", "my-repo", 140L, 1055L,
                "@claude_bot fix O12-F3");
        when(prMaintenanceSlashCommandHandler.tryHandle(bot, payload)).thenReturn(true);

        botWebhookService.handleInlineComment(bot, payload);

        verify(prMaintenanceSlashCommandHandler).tryHandle(bot, payload);
        verify(prWorkflowOrchestrator, never()).run(any(), any(), any(), any());
    }

    @Test
    void resolveConflictsComment_fromACallerOutsideTheWhitelist_runsNothing() {
        Bot bot = createBot("bot", "claude_bot");
        when(botService.getAllowedUsernames(bot)).thenReturn(Set.of("someone-else"));
        WebhookPayload payload = buildPrCommentPayload("Test", "my-repo", 140L, 1055L,
                "@claude_bot resolve-conflicts");

        botWebhookService.handlePrComment(bot, payload);

        verify(prMaintenanceSlashCommandHandler, never()).tryHandle(any(), any());
    }

    @Test
    void reviewPullRequest_opened_addsEyesReactionToPullRequest() {
        Bot bot = createBot("review", "review_bot");
        WebhookPayload payload = openedPrPayload();

        botWebhookService.reviewPullRequest(bot, payload, WebhookEventKind.PR_OPENED);

        verify(repositoryApiClient).addPullRequestReaction(
                "Test", "my-repo", 42L, Reactions.EYES);
        verify(prWorkflowOrchestrator).runAll(eq(bot), eq(payload), any());
    }

    @Test
    void reviewPullRequest_openedWithNoEnabledWorkflowsDoesNotReact() {
        Bot bot = createBot("review", "review_bot");
        bot.setWorkflowConfiguration(emptyPrConfiguration);
        WebhookPayload payload = openedPrPayload();

        botWebhookService.reviewPullRequest(bot, payload, WebhookEventKind.PR_OPENED);

        verify(repositoryApiClient, never()).addPullRequestReaction(any(), any(), any(), any());
        verify(prWorkflowOrchestrator).runAll(eq(bot), eq(payload), any());
    }

    @Test
    void reviewPullRequest_openedWithEnabledWorkflowsReacts() {
        Bot bot = createBotWithWorkflows("review", "review_bot", List.of("review"));
        WebhookPayload payload = openedPrPayload();

        botWebhookService.reviewPullRequest(bot, payload, WebhookEventKind.PR_OPENED);

        verify(repositoryApiClient).addPullRequestReaction(
                "Test", "my-repo", 42L, Reactions.EYES);
        verify(prWorkflowOrchestrator).runAll(eq(bot), eq(payload), any());
    }

    @Test
    void reviewPullRequest_reviewRequested_addsEyesReactionToPullRequest() {
        Bot bot = createBotWithWorkflows("review", "review_bot", List.of("review"));
        WebhookPayload payload = openedPrPayload();

        botWebhookService.reviewPullRequest(bot, payload, WebhookEventKind.PR_REVIEWER_ADDED);

        verify(repositoryApiClient).addPullRequestReaction(
                "Test", "my-repo", 42L, Reactions.EYES);
        verify(prWorkflowOrchestrator).runAll(bot, payload, WebhookEventKind.PR_REVIEWER_ADDED);
    }

    @Test
    void reviewPullRequest_openedWithoutRepositoryOwnerDoesNotReact() {
        Bot bot = createBot("review", "review_bot");
        WebhookPayload payload = openedPrPayload();
        payload.getRepository().setOwner(null);

        botWebhookService.reviewPullRequest(bot, payload, WebhookEventKind.PR_OPENED);

        verify(repositoryApiClient, never()).addPullRequestReaction(any(), any(), any(), any());
        verify(prWorkflowOrchestrator).runAll(eq(bot), eq(payload), any());
    }

    @Test
    void reviewPullRequest_openedFromDisallowedCallerDoesNotReact() {
        Bot bot = createBot("review", "review_bot");
        WebhookPayload payload = openedPrPayload();
        when(botService.getAllowedUsernames(bot)).thenReturn(Set.of("allowed_user"));

        botWebhookService.reviewPullRequest(bot, payload, WebhookEventKind.PR_OPENED);

        verify(repositoryPlatformFactory, never()).getApiClient(any());
        verify(prWorkflowOrchestrator, never()).runAll(eq(bot), eq(payload), any());
    }

    @Test
    void reviewPullRequest_reopened_doesNotAddReactionToPullRequest() {
        Bot bot = createBot("review", "review_bot");
        WebhookPayload payload = openedPrPayload();

        botWebhookService.reviewPullRequest(bot, payload, WebhookEventKind.PR_REOPENED);

        verify(repositoryApiClient, never()).addPullRequestReaction(any(), any(), any(), any());
        verify(prWorkflowOrchestrator).runAll(eq(bot), eq(payload), any());
    }

    @Test
    void reviewPullRequest_openedReactionFailureDoesNotBlockWorkflow() {
        Bot bot = createBot("review", "review_bot");
        WebhookPayload payload = openedPrPayload();
        doThrow(new RuntimeException("reaction api down"))
                .when(repositoryApiClient).addPullRequestReaction(any(), any(), any(), any());

        botWebhookService.reviewPullRequest(bot, payload, WebhookEventKind.PR_OPENED);

        verify(prWorkflowOrchestrator).runAll(eq(bot), eq(payload), any());
    }

    /**
     * Branch/ref allowlist gate on PR workflows (Issue #374). Verifies the
     * decision made in {@code BotWebhookService#reviewPullRequest} before the
     * orchestrator runs: an empty/null and a {@code *} filter are no-ops (the
     * workflow proceeds, matching the pre-filter behaviour), a matching ref
     * proceeds, and a non-matching ref short-circuits — the orchestrator and
     * the AI/git clients are never reached, so no workflow runs and no PR
     * comment is posted.
     */
    @Nested
    class BranchFilterGate {

        private WebhookPayload prPayloadWithBase(String baseRef) {
            WebhookPayload payload = new WebhookPayload();
            WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
            WebhookPayload.Head base = new WebhookPayload.Head();
            base.setRef(baseRef);
            pr.setBase(base);
            payload.setPullRequest(pr);
            return payload;
        }

        private WebhookPayload prPayloadNoBase() {
            WebhookPayload payload = new WebhookPayload();
            payload.setPullRequest(new WebhookPayload.PullRequest());
            return payload;
        }

        @ParameterizedTest(name = "filter \"{0}\", target {1}")
        @CsvSource(nullValues = "NULL", value = {
                "'', develop",
                "NULL, develop",
                "*, releases/1.2",
                "releases/*, releases/1.2",
                "refs/heads/develop, develop"})
        void filterAdmittingTheTargetBranch_proceeds(String branchFilter, String targetBranch) {
            Bot bot = createBot("b", "ai_bot");
            bot.setBranchFilter(branchFilter);
            botWebhookService.reviewPullRequest(bot, prPayloadWithBase(targetBranch), WebhookEventKind.PR_SYNCHRONIZED);
            verify(prWorkflowOrchestrator).runAll(any(Bot.class), any(WebhookPayload.class), any());
        }

        @Test
        void nonMatchingTargetBranch_skipsWorkflowAndClients() {
            Bot bot = createBot("b", "ai_bot");
            bot.setBranchFilter("releases/*");
            botWebhookService.reviewPullRequest(bot, prPayloadWithBase("main"), WebhookEventKind.PR_SYNCHRONIZED);
            verify(prWorkflowOrchestrator, never()).runAll(any(Bot.class), any(WebhookPayload.class), any());
            verify(aiClientFactory, never()).getClient(any());
            verify(repositoryPlatformFactory, never()).getApiClient(any());
        }

        @Test
        void nonMatchingFilter_noBaseRef_skipsWorkflow() {
            Bot bot = createBot("b", "ai_bot");
            bot.setBranchFilter("develop");
            botWebhookService.reviewPullRequest(bot, prPayloadNoBase(), WebhookEventKind.PR_SYNCHRONIZED);
            verify(prWorkflowOrchestrator, never()).runAll(any(Bot.class), any(WebhookPayload.class), any());
        }

        /** A "review again" comment on GitHub: the pull request is derived from the issue. */
        private WebhookPayload prPayloadWithoutHeadAndBase() {
            WebhookPayload payload = new WebhookPayload();
            WebhookPayload.Repository repository = new WebhookPayload.Repository();
            repository.setName("my-repo");
            repository.setOwner(owner("Test"));
            payload.setRepository(repository);
            WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
            pr.setNumber(42L);
            payload.setPullRequest(pr);
            return payload;
        }

        private void stubPullRequestDetails(String baseRef) {
            when(repositoryApiClient.getPullRequestDetails("Test", "my-repo", 42L))
                    .thenReturn(Optional.of(new PullRequestDetails(
                            "title", "body", PullRequestState.OPEN,
                            "feature/x", "abc123", baseRef, "def456")));
        }

        @Test
        void payloadWithoutHeadAndBase_isHydratedBeforeTheFilter_andProceedsOnAMatch() {
            Bot bot = createBot("b", "ai_bot");
            bot.setBranchFilter("main");
            stubPullRequestDetails("main");
            WebhookPayload payload = prPayloadWithoutHeadAndBase();

            botWebhookService.reviewPullRequest(bot, payload, WebhookEventKind.PR_SYNCHRONIZED);

            verify(prWorkflowOrchestrator).runAll(eq(bot), eq(payload), any());
            assertEquals("feature/x", payload.getPullRequest().getHead().getRef());
            assertEquals("abc123", payload.getPullRequest().getHead().getSha());
            assertEquals("main", payload.getPullRequest().getBase().getRef());
        }

        @Test
        void payloadWithoutHeadAndBase_isHydratedBeforeTheFilter_andSkippedOnAMismatch() {
            Bot bot = createBot("b", "ai_bot");
            bot.setBranchFilter("releases/*");
            stubPullRequestDetails("main");

            botWebhookService.reviewPullRequest(bot, prPayloadWithoutHeadAndBase(), WebhookEventKind.PR_SYNCHRONIZED);

            verify(prWorkflowOrchestrator, never()).runAll(any(Bot.class), any(WebhookPayload.class), any());
        }

        @Test
        void baseRefPreferredOverHeadRef() {
            // The filter applies to the PR target branch: a PR from feature/x
            // INTO releases/1.2 matches 'releases/*' even though the head ref
            // does not.
            Bot bot = createBot("b", "ai_bot");
            bot.setBranchFilter("releases/*");
            WebhookPayload payload = prPayloadWithBase("releases/1.2");
            WebhookPayload.Head head = new WebhookPayload.Head();
            head.setRef("feature/x");
            payload.getPullRequest().setHead(head);
            botWebhookService.reviewPullRequest(bot, payload, WebhookEventKind.PR_SYNCHRONIZED);
            verify(prWorkflowOrchestrator).runAll(any(Bot.class), any(WebhookPayload.class), any());
        }
    }

    /**
     * Source-branch allowlist gate on PR workflows (Issue #652): the same semantics as the
     * target {@link BranchFilterGate}, matched against the PR's head (source) branch.
     */
    @Nested
    class SourceBranchFilterGate {

        private WebhookPayload prPayload(String baseRef, String headRef) {
            WebhookPayload payload = new WebhookPayload();
            WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
            WebhookPayload.Head base = new WebhookPayload.Head();
            base.setRef(baseRef);
            pr.setBase(base);
            if (headRef != null) {
                WebhookPayload.Head head = new WebhookPayload.Head();
                head.setRef(headRef);
                pr.setHead(head);
            }
            payload.setPullRequest(pr);
            return payload;
        }

        @ParameterizedTest(name = "source filter \"{0}\", source {1}")
        @CsvSource(nullValues = "NULL", value = {
                "'', renovate/patch-x",
                "NULL, renovate/patch-x",
                "*, renovate/patch-x",
                "'feature/*,bugfix/*', feature/login",
                "refs/heads/feature/*, feature/login"})
        void filterAdmittingTheSourceBranch_proceeds(String sourceBranchFilter, String sourceBranch) {
            Bot bot = createBot("b", "ai_bot");
            bot.setSourceBranchFilter(sourceBranchFilter);
            botWebhookService.reviewPullRequest(bot, prPayload("main", sourceBranch), WebhookEventKind.PR_OPENED);
            verify(prWorkflowOrchestrator).runAll(any(Bot.class), any(WebhookPayload.class), any());
        }

        @Test
        void nonMatchingSourceBranch_skipsWorkflowAndClients() {
            Bot bot = createBot("b", "ai_bot");
            bot.setSourceBranchFilter("feature/*,bugfix/*");
            CompletableFuture<Boolean> result = botWebhookService.reviewPullRequest(bot,
                    prPayload("main", "renovate/patch-x"), WebhookEventKind.PR_OPENED);
            assertFalse(result.join());
            verify(prWorkflowOrchestrator, never()).runAll(any(Bot.class), any(WebhookPayload.class), any());
            verify(aiClientFactory, never()).getClient(any());
            verify(repositoryPlatformFactory, never()).getApiClient(any());
        }

        @Test
        void nonMatchingFilter_noHeadRef_skipsWorkflow() {
            Bot bot = createBot("b", "ai_bot");
            bot.setSourceBranchFilter("feature/*");
            botWebhookService.reviewPullRequest(bot, prPayload("main", null), WebhookEventKind.PR_SYNCHRONIZED);
            verify(prWorkflowOrchestrator, never()).runAll(any(Bot.class), any(WebhookPayload.class), any());
        }

        @Test
        void sourceFilterIsMatchedAgainstTheHeadRef_notTheBaseRef() {
            // A PR from renovate/x INTO feature/base: the base ref matches 'feature/*',
            // the head ref does not.
            Bot bot = createBot("b", "ai_bot");
            bot.setSourceBranchFilter("feature/*");
            botWebhookService.reviewPullRequest(bot, prPayload("feature/base", "renovate/x"),
                    WebhookEventKind.PR_SYNCHRONIZED);
            verify(prWorkflowOrchestrator, never()).runAll(any(Bot.class), any(WebhookPayload.class), any());
        }

        @ParameterizedTest(name = "target {0}, source {1} -> runs {2}")
        @CsvSource({
                "main, feature/x, true",
                "develop, feature/x, false",
                "main, renovate/x, false"})
        void bothFiltersMustAdmitThePullRequest(String targetBranch, String sourceBranch, boolean runs) {
            Bot bot = createBot("b", "ai_bot");
            bot.setBranchFilter("main");
            bot.setSourceBranchFilter("feature/*");
            botWebhookService.reviewPullRequest(bot, prPayload(targetBranch, sourceBranch),
                    WebhookEventKind.PR_SYNCHRONIZED);
            verify(prWorkflowOrchestrator, runs ? times(1) : never())
                    .runAll(any(Bot.class), any(WebhookPayload.class), any());
        }
    }

    @Test
    void writerBot_assignedToIssueCreatesImprovedIssueWhenReady() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssuePayload("Test", "my-repo", 12L, "Vague issue", "Do something");
        AgentSession session = new AgentSession("Test", "my-repo", 12L, "Vague issue");

        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repositoryApiClient);
        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.empty());
        when(repositoryApiClient.getIssueDetails("Test", "my-repo", 12L))
                .thenReturn(ISSUE_BY_TOM);
        when(agentSessionService.createSession("Test", "my-repo", 12L, "Vague issue",
                AgentSession.AgentSessionType.WRITER, "tom")).thenReturn(session);
        when(repositoryApiClient.getDefaultBranch("Test", "my-repo")).thenReturn("main");
        when(workspaceService.prepareWorkspace(
                eq(repositoryPlatform), eq("Test"), eq("my-repo"), eq("main"), any()))
                .thenReturn(WorkspaceResult.success(Workspace.unmanaged(Path.of("/tmp/writer-test-workspace"))));
        when(repositoryApiClient.getRepositoryTree("Test", "my-repo", "main")).thenReturn(List.of());
        when(agentSessionService.toAiMessages(session)).thenReturn(List.of());
        when(aiClient.chat(any(), any(), eq(List.of()), startsWith("Writer prompt"), eq(4096))).thenReturn(ChatTurn.text("""
                {"qualityAssessment":"Missing acceptance criteria","revisedIssueDraft":"## Goal\\nDo something testable","assumptions":[],"openQuestions":[],"readyToCreate":true}
                """));
        when(repositoryApiClient.createIssue(eq("Test"), eq("my-repo"), eq("AI Created Issue: Vague issue"), any()))
                .thenReturn(99L);

        botWebhookService.handleIssueAssigned(bot, payload);

        verify(repositoryApiClient).addIssueReaction("Test", "my-repo", 12L, Reactions.EYES);
        verify(repositoryApiClient).createIssue(eq("Test"), eq("my-repo"),
                eq("AI Created Issue: Vague issue"), ArgumentMatchers.contains("Originates from #12"));
        verify(agentSessionService).setGeneratedIssueNumber(session, 99L);
    }

    @Test
    void writerBot_issueAssignmentReactionFailureDoesNotBlockWorkflow() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssuePayload("Test", "my-repo", 12L, "Vague issue", "Do something");
        doThrow(new RuntimeException("reaction api down"))
                .when(repositoryApiClient).addIssueReaction(any(), any(), any(), any());

        botWebhookService.handleIssueAssigned(bot, payload);

        verify(repositoryApiClient).addIssueReaction(
                "Test", "my-repo", 12L, Reactions.EYES);
        verify(repositoryApiClient).getIssueDetails("Test", "my-repo", 12L);
    }

    @Test
    void issueAssignmentWithNoConfiguredWorkflowDoesNotReact() {
        Bot bot = createBot("writer", "writer_bot");
        bot.setIssueWorkflowConfiguration(null);
        WebhookPayload payload = buildIssuePayload("Test", "my-repo", 12L, "Vague issue", "Do something");

        botWebhookService.handleIssueAssigned(bot, payload);

        verify(repositoryApiClient, never()).addIssueReaction(any(), any(), any(), any());
    }

    @Test
    void writerBot_assignedToIssueCreatesImprovedIssueWhenAiAddsIntroTextBeforeJson() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssuePayload("Test", "my-repo", 12L, "Vague issue", "Do something");
        AgentSession session = new AgentSession("Test", "my-repo", 12L, "Vague issue");

        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repositoryApiClient);
        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.empty());
        when(repositoryApiClient.getIssueDetails("Test", "my-repo", 12L))
                .thenReturn(ISSUE_BY_TOM);
        when(agentSessionService.createSession("Test", "my-repo", 12L, "Vague issue",
                AgentSession.AgentSessionType.WRITER, "tom")).thenReturn(session);
        when(repositoryApiClient.getDefaultBranch("Test", "my-repo")).thenReturn("main");
        when(workspaceService.prepareWorkspace(
                eq(repositoryPlatform), eq("Test"), eq("my-repo"), eq("main"), any()))
                .thenReturn(WorkspaceResult.success(Workspace.unmanaged(Path.of("/tmp/writer-test-workspace"))));
        when(repositoryApiClient.getRepositoryTree("Test", "my-repo", "main")).thenReturn(List.of());
        when(agentSessionService.toAiMessages(session)).thenReturn(List.of());
        when(aiClient.chat(any(), any(), eq(List.of()), startsWith("Writer prompt"), eq(4096))).thenReturn(ChatTurn.text("""
                Now I have enough context. Let me look at the exact filtering logic in the webhook handlers.

                {"qualityAssessment":"Missing acceptance criteria","revisedIssueDraft":"## Goal\\nDo something testable","assumptions":[],"openQuestions":[],"readyToCreate":true}
                """));
        when(repositoryApiClient.createIssue(eq("Test"), eq("my-repo"), eq("AI Created Issue: Vague issue"), any()))
                .thenReturn(99L);

        botWebhookService.handleIssueAssigned(bot, payload);

        verify(repositoryApiClient).createIssue(eq("Test"), eq("my-repo"),
                eq("AI Created Issue: Vague issue"), ArgumentMatchers.contains("Originates from #12"));
        verify(repositoryApiClient, never()).postIssueComment(eq("Test"), eq("my-repo"), eq(12L),
                ArgumentMatchers.contains("I need the issue author to answer these questions"));
        verify(agentSessionService).setGeneratedIssueNumber(session, 99L);
    }

    @Test
    void writerBot_concurrentAssignmentDuplicateSessionDoesNotStartSecondAgent() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssuePayload("Test", "my-repo", 12L, "Vague issue", "Do something");

        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repositoryApiClient);
        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.empty());
        when(repositoryApiClient.getIssueDetails("Test", "my-repo", 12L))
                .thenReturn(ISSUE_BY_TOM);
        when(repositoryApiClient.getDefaultBranch("Test", "my-repo")).thenReturn("main");
        when(agentSessionService.createSession("Test", "my-repo", 12L, "Vague issue",
                AgentSession.AgentSessionType.WRITER, "tom"))
                .thenThrow(new DataIntegrityViolationException("duplicate session"));

        botWebhookService.handleIssueAssigned(bot, payload);

        verify(workspaceService, never()).prepareWorkspace(any(), any(), any(), any(), any());
        verify(repositoryApiClient, never()).createIssue(any(), any(), any(), any());
    }

    @Test
    void writerBot_assignmentKickoffFailureResetsSessionFromUpdating() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssuePayload("Test", "my-repo", 12L, "Vague issue", "Do something");
        AgentSession session = new AgentSession("Test", "my-repo", 12L, "Vague issue");

        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repositoryApiClient);
        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.empty());
        when(repositoryApiClient.getIssueDetails("Test", "my-repo", 12L))
                .thenReturn(ISSUE_BY_TOM);
        when(agentSessionService.createSession("Test", "my-repo", 12L, "Vague issue",
                AgentSession.AgentSessionType.WRITER, "tom")).thenReturn(session);
        when(repositoryApiClient.getDefaultBranch("Test", "my-repo")).thenReturn("main");
        doThrow(new RuntimeException("kickoff comment failed"))
                .doReturn(null)
                .when(repositoryApiClient).postIssueComment(eq("Test"), eq("my-repo"), eq(12L), any());

        botWebhookService.handleIssueAssigned(bot, payload);

        verify(agentSessionService).setStatus(session, AgentSession.AgentSessionStatus.UPDATING);
        verify(agentSessionService).setStatus(session, AgentSession.AgentSessionStatus.FAILED);
        verify(workspaceService, never()).prepareWorkspace(any(), any(), any(), any(), any());
    }

    @Test
    void writerBot_commentWhenSessionCannotBeClaimedDoesNotStartSecondAgent() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssueCommentPayload("Test", "my-repo", 12L,
                "Vague issue", "Do something", "tom", "More details");
        AgentSession session = new AgentSession("Test", "my-repo", 12L, "Vague issue");
        session.setSessionType(AgentSession.AgentSessionType.WRITER);
        session.setIssueAuthorUsername("tom");

        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        // No whitelist: every commenter may answer the writer.
        when(botService.isUsernameInSet(any(), eq("tom"))).thenReturn(true);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.of(session));
        when(agentSessionService.claimSessionForUpdate("Test", "my-repo", 12L,
                AgentSession.AgentSessionType.WRITER)).thenReturn(Optional.empty());

        botWebhookService.handleIssueComment(bot, payload);

        verify(workspaceService, never()).prepareWorkspace(any(), any(), any(), any(), any());
        verify(repositoryApiClient, never()).createIssue(any(), any(), any(), any());
    }

    @Test
    void writerBot_branchSwitcherRequestSwitchesWorkspaceBeforeContextTools() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssuePayload("Test", "my-repo", 12L, "Vague issue", "Do something");
        AgentSession session = new AgentSession("Test", "my-repo", 12L, "Vague issue");
        Workspace workspace = Workspace.unmanaged(Path.of("/tmp/writer-test-workspace"));

        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repositoryApiClient);
        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.empty());
        when(repositoryApiClient.getIssueDetails("Test", "my-repo", 12L))
                .thenReturn(ISSUE_BY_TOM);
        when(agentSessionService.createSession("Test", "my-repo", 12L, "Vague issue",
                AgentSession.AgentSessionType.WRITER, "tom")).thenReturn(session);
        when(repositoryApiClient.getDefaultBranch("Test", "my-repo")).thenReturn("main");
        when(workspaceService.prepareWorkspace(
                eq(repositoryPlatform), eq("Test"), eq("my-repo"), eq("main"), any()))
                .thenReturn(WorkspaceResult.success(workspace));
        when(repositoryApiClient.getRepositoryTree("Test", "my-repo", "main")).thenReturn(List.of());
        when(agentSessionService.toAiMessages(session)).thenReturn(List.of());
        when(aiClient.chat(any(), any(), eq(List.of()), startsWith("Writer prompt"), eq(4096)))
                .thenReturn(ChatTurn.text("""
                        {"qualityAssessment":"Needs repo context","requestTools":[{"id":"1","tool":"branch-switcher","args":["develop"]},{"id":"2","tool":"cat","args":["README.md"]}],"readyToCreate":false}
                        """))
                .thenReturn(ChatTurn.text("""
                        {"qualityAssessment":"Ready","revisedIssueDraft":"## Goal\\nDo something testable","assumptions":[],"openQuestions":[],"readyToCreate":true}
                        """));
        when(toolExecutionService.executeContextTool(workspace, "branch-switcher", List.of("develop")))
                .thenReturn(new ToolResult(true, 0, "Switched workspace branch to: develop", ""));
        when(toolExecutionService.executeContextTool(workspace, "cat", List.of("README.md")))
                .thenReturn(new ToolResult(true, 0, "README contents", ""));
        when(repositoryApiClient.createIssue(eq("Test"), eq("my-repo"), eq("AI Created Issue: Vague issue"), any()))
                .thenReturn(99L);

        botWebhookService.handleIssueAssigned(bot, payload);

        verify(toolExecutionService).executeContextTool(workspace, "branch-switcher", List.of("develop"));
        verify(toolExecutionService).executeContextTool(workspace, "cat", List.of("README.md"));
        verify(agentSessionService).setBranchName(session, "develop");
        verify(agentSessionService).setGeneratedIssueNumber(session, 99L);
    }

    @Test
    void writerBot_existingCodingSessionPostsCloneNotice() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssuePayload("Test", "my-repo", 12L, "Vague issue", "Do something");
        AgentSession codingSession = new AgentSession("Test", "my-repo", 12L, "Vague issue");

        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repositoryApiClient);
        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L))
                .thenReturn(Optional.of(codingSession));

        botWebhookService.handleIssueAssigned(bot, payload);

        verify(repositoryApiClient).postIssueComment(eq("Test"), eq("my-repo"), eq(12L),
                ArgumentMatchers.contains("Please clone the issue"));
        verify(agentSessionService, never()).createSession(any(), any(), any(), any(), any(), any());
        verify(repositoryApiClient, never()).createIssue(any(), any(), any(), any());
    }

    @Test
    void writerBot_createIssueReturnsNullMarksSessionFailed() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssuePayload("Test", "my-repo", 12L, "Vague issue", "Do something");
        AgentSession session = new AgentSession("Test", "my-repo", 12L, "Vague issue");

        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repositoryApiClient);
        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.empty());
        when(repositoryApiClient.getIssueDetails("Test", "my-repo", 12L))
                .thenReturn(ISSUE_BY_TOM);
        when(agentSessionService.createSession("Test", "my-repo", 12L, "Vague issue",
                AgentSession.AgentSessionType.WRITER, "tom")).thenReturn(session);
        when(repositoryApiClient.getDefaultBranch("Test", "my-repo")).thenReturn("main");
        when(workspaceService.prepareWorkspace(
                eq(repositoryPlatform), eq("Test"), eq("my-repo"), eq("main"), any()))
                .thenReturn(WorkspaceResult.success(Workspace.unmanaged(Path.of("/tmp/writer-test-workspace"))));
        when(repositoryApiClient.getRepositoryTree("Test", "my-repo", "main")).thenReturn(List.of());
        when(agentSessionService.toAiMessages(session)).thenReturn(List.of());
        when(aiClient.chat(any(), any(), eq(List.of()), startsWith("Writer prompt"), eq(4096))).thenReturn(ChatTurn.text("""
                {"qualityAssessment":"Missing acceptance criteria","revisedIssueDraft":"## Goal\\nDo something testable","assumptions":[],"openQuestions":[],"readyToCreate":true}
                """));
        when(repositoryApiClient.createIssue(eq("Test"), eq("my-repo"), eq("AI Created Issue: Vague issue"), any()))
                .thenReturn(null);

        botWebhookService.handleIssueAssigned(bot, payload);

        verify(agentSessionService).setStatus(session, AgentSession.AgentSessionStatus.FAILED);
        verify(agentSessionService, never()).setGeneratedIssueNumber(any(), any());
        verify(repositoryApiClient).postIssueComment(eq("Test"), eq("my-repo"), eq(12L),
                ArgumentMatchers.contains("creating it failed"));
    }

    @Test
    void writerBot_assignmentFailurePostsVisibleErrorComment() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssuePayload("Test", "my-repo", 12L, "Vague issue", "Do something");
        AgentSession session = new AgentSession("Test", "my-repo", 12L, "Vague issue");

        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repositoryApiClient);
        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.empty());
        when(repositoryApiClient.getIssueDetails("Test", "my-repo", 12L))
                .thenReturn(ISSUE_BY_TOM);
        when(agentSessionService.createSession("Test", "my-repo", 12L, "Vague issue",
                AgentSession.AgentSessionType.WRITER, "tom")).thenReturn(session);
        when(repositoryApiClient.getDefaultBranch("Test", "my-repo")).thenReturn("main");
        when(workspaceService.prepareWorkspace(
                eq(repositoryPlatform), eq("Test"), eq("my-repo"), eq("main"), any()))
                .thenReturn(WorkspaceResult.success(Workspace.unmanaged(Path.of("/tmp/writer-test-workspace"))));
        when(repositoryApiClient.getRepositoryTree("Test", "my-repo", "main")).thenReturn(List.of());
        when(agentSessionService.toAiMessages(session)).thenReturn(List.of());
        when(aiClient.chat(any(), any(), eq(List.of()), startsWith("Writer prompt"), eq(4096)))
                .thenThrow(new RuntimeException("simulated loop failure"));

        botWebhookService.handleIssueAssigned(bot, payload);

        verify(agentSessionService).setStatus(session, AgentSession.AgentSessionStatus.FAILED);
        verify(repositoryApiClient).postIssueComment(eq("Test"), eq("my-repo"), eq(12L),
                ArgumentMatchers.contains("simulated loop failure"));
    }

    @Test
    void writerBot_clarifyingQuestionsResetSessionToWaiting() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssuePayload("Test", "my-repo", 12L, "Vague issue", "Do something");
        AgentSession session = new AgentSession("Test", "my-repo", 12L, "Vague issue");

        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repositoryApiClient);
        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.empty());
        when(repositoryApiClient.getIssueDetails("Test", "my-repo", 12L))
                .thenReturn(ISSUE_BY_TOM);
        when(agentSessionService.createSession("Test", "my-repo", 12L, "Vague issue",
                AgentSession.AgentSessionType.WRITER, "tom")).thenReturn(session);
        when(repositoryApiClient.getDefaultBranch("Test", "my-repo")).thenReturn("main");
        when(workspaceService.prepareWorkspace(
                eq(repositoryPlatform), eq("Test"), eq("my-repo"), eq("main"), any()))
                .thenReturn(WorkspaceResult.success(Workspace.unmanaged(Path.of("/tmp/writer-test-workspace"))));
        when(repositoryApiClient.getRepositoryTree("Test", "my-repo", "main")).thenReturn(List.of());
        when(agentSessionService.toAiMessages(session)).thenReturn(List.of());
        when(aiClient.chat(any(), any(), eq(List.of()), startsWith("Writer prompt"), eq(4096))).thenReturn(ChatTurn.text("""
                {"qualityAssessment":"Missing target behavior","clarifyingQuestions":["What should happen?"],"readyToCreate":false}
                """));

        botWebhookService.handleIssueAssigned(bot, payload);

        verify(agentSessionService).setStatus(session, AgentSession.AgentSessionStatus.IN_PROGRESS);
        verify(repositoryApiClient).postIssueComment(eq("Test"), eq("my-repo"), eq(12L),
                ArgumentMatchers.contains("What should happen?"));
        verify(repositoryApiClient, never()).createIssue(any(), any(), any(), any());
    }

    @Test
    void writerBot_contextRoundLimitResetsSessionAndPostsNotice() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssuePayload("Test", "my-repo", 12L, "Vague issue", "Do something");
        AgentSession session = new AgentSession("Test", "my-repo", 12L, "Vague issue");
        Workspace workspace = Workspace.unmanaged(Path.of("/tmp/writer-test-workspace"));
        String contextRequest = """
                {"qualityAssessment":"Needs context","requestTools":[{"id":"1","tool":"cat","args":["README.md"]}],"readyToCreate":true}
                """;

        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repositoryApiClient);
        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.empty());
        when(repositoryApiClient.getIssueDetails("Test", "my-repo", 12L))
                .thenReturn(ISSUE_BY_TOM);
        when(agentSessionService.createSession("Test", "my-repo", 12L, "Vague issue",
                AgentSession.AgentSessionType.WRITER, "tom")).thenReturn(session);
        when(repositoryApiClient.getDefaultBranch("Test", "my-repo")).thenReturn("main");
        when(workspaceService.prepareWorkspace(
                eq(repositoryPlatform), eq("Test"), eq("my-repo"), eq("main"), any()))
                .thenReturn(WorkspaceResult.success(workspace));
        when(repositoryApiClient.getRepositoryTree("Test", "my-repo", "main")).thenReturn(List.of());
        when(agentSessionService.toAiMessages(session)).thenReturn(List.of());
        when(aiClient.chat(any(), any(), eq(List.of()), startsWith("Writer prompt"), eq(4096)))
                .thenReturn(ChatTurn.text(contextRequest), ChatTurn.text(contextRequest), ChatTurn.text(contextRequest),
                        ChatTurn.text(contextRequest), ChatTurn.text(contextRequest), ChatTurn.text(contextRequest));
        when(toolExecutionService.executeContextTool(workspace, "cat", List.of("README.md")))
                .thenReturn(new ToolResult(true, 0, "README contents", ""));

        botWebhookService.handleIssueAssigned(bot, payload);

        verify(agentSessionService).setStatus(session, AgentSession.AgentSessionStatus.IN_PROGRESS);
        verify(repositoryApiClient).postIssueComment(eq("Test"), eq("my-repo"), eq(12L),
                ArgumentMatchers.contains("I need more context"));
        verify(repositoryApiClient, never()).createIssue(any(), any(), any(), any());
    }

    @Test
    void writerBot_canContinueThroughFourContextRoundsBeforeCreatingIssue() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssuePayload("Test", "my-repo", 12L, "Vague issue", "Do something");
        AgentSession session = new AgentSession("Test", "my-repo", 12L, "Vague issue");
        Workspace workspace = Workspace.unmanaged(Path.of("/tmp/writer-test-workspace"));
        String contextRequest = """
                {"qualityAssessment":"Needs context","requestTools":[{"id":"1","tool":"cat","args":["README.md"]}],"readyToCreate":false}
                """;
        String finalResponse = """
                {"qualityAssessment":"Ready","revisedIssueDraft":"## Goal\\nDo something testable","assumptions":[],"openQuestions":[],"readyToCreate":true}
                """;

        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repositoryApiClient);
        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.empty());
        when(repositoryApiClient.getIssueDetails("Test", "my-repo", 12L))
                .thenReturn(ISSUE_BY_TOM);
        when(agentSessionService.createSession("Test", "my-repo", 12L, "Vague issue",
                AgentSession.AgentSessionType.WRITER, "tom")).thenReturn(session);
        when(repositoryApiClient.getDefaultBranch("Test", "my-repo")).thenReturn("main");
        when(workspaceService.prepareWorkspace(
                eq(repositoryPlatform), eq("Test"), eq("my-repo"), eq("main"), any()))
                .thenReturn(WorkspaceResult.success(workspace));
        when(repositoryApiClient.getRepositoryTree("Test", "my-repo", "main")).thenReturn(List.of());
        when(agentSessionService.toAiMessages(session)).thenReturn(List.of());
        when(aiClient.chat(any(), any(), eq(List.of()), startsWith("Writer prompt"), eq(4096)))
                .thenReturn(ChatTurn.text(contextRequest), ChatTurn.text(contextRequest), ChatTurn.text(contextRequest), ChatTurn.text(contextRequest), ChatTurn.text(finalResponse));
        when(toolExecutionService.executeContextTool(workspace, "cat", List.of("README.md")))
                .thenReturn(new ToolResult(true, 0, "README contents", ""));
        when(repositoryApiClient.createIssue(eq("Test"), eq("my-repo"), eq("AI Created Issue: Vague issue"), any()))
                .thenReturn(99L);

        botWebhookService.handleIssueAssigned(bot, payload);

        verify(repositoryApiClient).createIssue(eq("Test"), eq("my-repo"),
                eq("AI Created Issue: Vague issue"), ArgumentMatchers.contains("Originates from #12"));
        verify(repositoryApiClient, never()).postIssueComment(eq("Test"), eq("my-repo"), eq(12L),
                ArgumentMatchers.contains("I need more context"));
    }

    @Test
    void writerBot_followUpFailurePostsVisibleErrorCommentAndResetsSession() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssueCommentPayload("Test", "my-repo", 12L,
                "Vague issue", "Do something", "tom", "More details");
        AgentSession session = new AgentSession("Test", "my-repo", 12L, "Vague issue");
        session.setSessionType(AgentSession.AgentSessionType.WRITER);
        session.setIssueAuthorUsername("tom");

        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        // No whitelist: every commenter may answer the writer.
        when(botService.isUsernameInSet(any(), eq("tom"))).thenReturn(true);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.of(session));
        when(agentSessionService.claimSessionForUpdate("Test", "my-repo", 12L,
                AgentSession.AgentSessionType.WRITER)).thenReturn(Optional.of(session));
        // The follow-up flow rebinds to the compacted managed entity; return the
        // same session so subsequent state reads are preserved.
        when(agentSessionService.compactContextWindow(any())).thenReturn(session);
        when(repositoryApiClient.getDefaultBranch("Test", "my-repo")).thenReturn("main");
        when(workspaceService.prepareWorkspace(
                eq(repositoryPlatform), eq("Test"), eq("my-repo"), eq("main"), any()))
                .thenReturn(WorkspaceResult.success(Workspace.unmanaged(Path.of("/tmp/writer-test-workspace"))));
        when(agentSessionService.toAiMessages(session)).thenReturn(List.of());
        when(aiClient.chat(any(), any(), eq(List.of()), startsWith("Writer prompt"), eq(4096)))
                .thenThrow(new RuntimeException("follow-up failure"));

        botWebhookService.handleIssueComment(bot, payload);

        verify(agentSessionService).setStatus(session, AgentSession.AgentSessionStatus.IN_PROGRESS);
        verify(repositoryApiClient).postIssueComment(eq("Test"), eq("my-repo"), eq(12L),
                ArgumentMatchers.contains("follow-up failure"));
    }

    @Test
    void codingBot_issueComment_appliesMcpToolWhitelistBeforeAgentHandling() {
        Bot bot = createBot("coder", "coder_bot");
        WebhookPayload payload = buildIssueCommentPayload("Test", "my-repo", 12L,
                "Implement feature", "Body", "tom", "Please continue");
        McpConfiguration mcpConfiguration = new McpConfiguration();
        mcpConfiguration.setId(77L);
        mcpConfiguration.setName("GitHub MCP");
        mcpConfiguration.setJsonContent("[{\"name\":\"github\",\"url\":\"https://example.test/mcp\"}]");
        bot.setMcpConfiguration(mcpConfiguration);
        McpToolCatalog discovered = new McpToolCatalog(List.of(
                new McpToolDefinition("github", "search", null, null,
                        Map.of(), "mcp:github:search")
        ));

        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        when(mcpOrchestrationService.discoverTools(mcpConfiguration)).thenReturn(discovered);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.empty());
        when(agentSessionService.getSessionByPr("Test", "my-repo", 12L)).thenReturn(Optional.empty());

        botWebhookService.handleIssueComment(bot, payload);

        verify(mcpToolSelectionService).filterCatalogForPrompt(mcpConfiguration, discovered);
    }

    @Nested
    class HandlePrCommentTests {

        private static final String OWNER = "Test";
        private static final String REPO = "my-repo";
        private static final long PR_NUMBER = 140L;
        private static final long COMMENT_ID = 1055L;

        private WebhookPayload prCommentPayload;

        @BeforeEach
        void setUpPayload() {
            prCommentPayload = buildPrCommentPayload(OWNER, REPO, PR_NUMBER, COMMENT_ID,
                    "@claude_bot please do something");
            // Both factories return the shared repository client mock
            lenient().when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repositoryApiClient);
            lenient().when(aiClientFactory.getClient(any())).thenReturn(null); // not reached in these tests
        }

        /** For tests where the agent path is taken, stub workspace to fail quickly. */
        private void stubAgentPath(AgentSession session) {
            lenient().when(workspaceService.prepareWorkspace(any(), any(), any(), any(), any()))
                    .thenReturn(WorkspaceResult.failure("routing test"));
        }

        @Test
        void agentSessionFoundByIssueNumber_routesToAgent() {
            AgentSession session = agentSession(OWNER, REPO, PR_NUMBER);
            when(agentSessionService.getSessionByIssue(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.of(session));
            stubAgentPath(session);

            botWebhookService.handlePrComment(createBot("bot", "claude_bot"), prCommentPayload);

            // Agent path: AgentSessionService.setStatus(UPDATING) must be called
            verify(agentSessionService).setStatus(any(AgentSession.class),
                    eq(AgentSession.AgentSessionStatus.UPDATING));
            // Review path's SessionService.getOrCreateSession must NOT be called
            verify(sessionService, never()).getOrCreateSession(any(), any(), any(), any());
        }

        @Test
        void agentSessionFoundByPrNumber_fallback_routesToAgent() {
            // First lookup (by issue/PR number) finds nothing – second lookup (by PR number) finds session
            when(agentSessionService.getSessionByIssue(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());
            AgentSession session = agentSession(OWNER, REPO, PR_NUMBER);
            when(agentSessionService.getSessionByPr(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.of(session));
            stubAgentPath(session);

            botWebhookService.handlePrComment(createBot("bot", "claude_bot"), prCommentPayload);

            // getSessionByPr is called in handlePrComment AND again inside handleIssueComment
            verify(agentSessionService, atLeastOnce()).getSessionByPr(OWNER, REPO, PR_NUMBER);
            verify(agentSessionService).setStatus(any(AgentSession.class),
                    eq(AgentSession.AgentSessionStatus.UPDATING));
            verify(sessionService, never()).getOrCreateSession(any(), any(), any(), any());
        }

        @Test
        void onGitLab_continuesTheSessionThatOwnsTheMergeRequest_notTheIssueWithItsNumber() {
            // Issue #12's session opened merge request !140; issue #140 has a session of its
            // own. GitLab numbers issues and merge requests separately.
            Bot bot = createBot("bot", "claude_bot");
            doReturn(false).when(repositoryPlatform).sharesIssueAndPullRequestNumbers();
            AgentSession owning = new AgentSession(OWNER, REPO, 12L, "owning issue");
            owning.setPrNumber(PR_NUMBER);
            AgentSession unrelated = new AgentSession(OWNER, REPO, PR_NUMBER, "unrelated issue");
            lenient().when(agentSessionService.getSessionByIssue(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.of(unrelated));
            when(agentSessionService.getSessionByIssue(OWNER, REPO, 12L)).thenReturn(Optional.of(owning));
            when(agentSessionService.getSessionByPr(OWNER, REPO, PR_NUMBER)).thenReturn(Optional.of(owning));
            stubAgentPath(owning);

            botWebhookService.handlePrComment(bot, prCommentPayload);

            verify(agentSessionService).setStatus(owning, AgentSession.AgentSessionStatus.UPDATING);
            verify(agentSessionService, never()).setStatus(eq(unrelated), any());
            // Replies go to the session's issue, never to issue #140.
            verify(repositoryApiClient).postIssueComment(eq(OWNER), eq(REPO), eq(12L), any());
            verify(repositoryApiClient, never()).postIssueComment(any(), any(), eq(PR_NUMBER), any());
        }

        @Test
        void noAgentSession_routesToCodeReviewHandler() {
            when(agentSessionService.getSessionByIssue(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());
            when(agentSessionService.getSessionByPr(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());

            botWebhookService.handlePrComment(createBot("bot", "claude_bot"), prCommentPayload);

            // Review path: SessionService.getOrCreateSession must be called
            verify(sessionService).getOrCreateSession(OWNER, REPO, PR_NUMBER, "system-prompt:1");
            // Agent path's setStatus must NOT be called
            verify(agentSessionService, never()).setStatus(any(), any());
        }

        @Test
        void noAgentSession_issueNumberLookupCalledBeforePrNumberLookup() {
            when(agentSessionService.getSessionByIssue(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());
            when(agentSessionService.getSessionByPr(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());

            botWebhookService.handlePrComment(createBot("bot", "claude_bot"), prCommentPayload);

            // Verify lookup order: issue first, PR second
            var inOrder = inOrder(agentSessionService);
            inOrder.verify(agentSessionService).getSessionByIssue(OWNER, REPO, PR_NUMBER);
            inOrder.verify(agentSessionService).getSessionByPr(OWNER, REPO, PR_NUMBER);
        }

        @Test
        void agentSessionFoundByIssueNumber_prLookupIsSkipped() {
            AgentSession session = agentSession(OWNER, REPO, PR_NUMBER);
            when(agentSessionService.getSessionByIssue(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.of(session));
            stubAgentPath(session);

            botWebhookService.handlePrComment(createBot("bot", "claude_bot"), prCommentPayload);

            // Short-circuit: PR-number lookup must not be called
            verify(agentSessionService, never()).getSessionByPr(any(), any(), any());
        }

        @Test
        void agentSessionExists_humanCommentOnBotCreatedPr_routesToAgent() {
            // Bot created the PR (PR author is the bot username), human follows up with a comment.
            // The author check must NOT block this because the coding agent IS the PR author.
            WebhookPayload botAuthoredPrPayload = buildPrCommentPayload(OWNER, REPO, PR_NUMBER, COMMENT_ID,
                    "@claude_bot look at this");
            // Set PR author to the bot's username
            botAuthoredPrPayload.getPullRequest().setUser(owner("claude_bot"));
            // Comment is from a human
            botAuthoredPrPayload.getComment().getUser().setLogin("human_reviewer");
            botAuthoredPrPayload.getSender().setLogin("human_reviewer");

            AgentSession session = agentSession(OWNER, REPO, PR_NUMBER);
            when(agentSessionService.getSessionByIssue(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.of(session));
            stubAgentPath(session);

            botWebhookService.handlePrComment(createBot("bot", "claude_bot"), botAuthoredPrPayload);

            // Must route to the agent even though commenter != PR author
            verify(agentSessionService).setStatus(any(AgentSession.class),
                    eq(AgentSession.AgentSessionStatus.UPDATING));
            verify(sessionService, never()).getOrCreateSession(any(), any(), any(), any());
        }

        @Test
        void noAgentSession_noWhitelist_nonAuthorComment_isAllowed() {
            // No whitelist configured → any user mentioning the bot may interact,
            // even if they are NOT the PR author.
            WebhookPayload nonAuthorPayload = buildPrCommentPayload(OWNER, REPO, PR_NUMBER, COMMENT_ID,
                    "@claude_bot please review");
            nonAuthorPayload.getComment().getUser().setLogin("other_user");
            nonAuthorPayload.getSender().setLogin("other_user");

            when(agentSessionService.getSessionByIssue(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());
            when(agentSessionService.getSessionByPr(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());

            botWebhookService.handlePrComment(createBot("bot", "claude_bot"), nonAuthorPayload);

            // Non-author but no whitelist → code-review path is entered
            verify(sessionService).getOrCreateSession(OWNER, REPO, PR_NUMBER, "system-prompt:1");
            verify(agentSessionService, never()).setStatus(any(), any());
        }

        @Test
        void noAgentSession_whitelist_nonAuthorNotInWhitelist_isIgnored() {
            // Whitelist configured and commenter is not in it → rejected.
            WebhookPayload nonAuthorPayload = buildPrCommentPayload(OWNER, REPO, PR_NUMBER, COMMENT_ID,
                    "@claude_bot please review");
            nonAuthorPayload.getComment().getUser().setLogin("stranger");
            nonAuthorPayload.getSender().setLogin("stranger");

            Bot bot = createBot("bot", "claude_bot");
            bot.setUserWhitelist("alice, bob");
            Set<String> allowedSet = Set.of("alice", "bob");
            when(botService.getAllowedUsernames(bot)).thenReturn(allowedSet);
            when(botService.isUsernameInSet(eq(allowedSet), eq("stranger"))).thenReturn(false);

            botWebhookService.handlePrComment(bot, nonAuthorPayload);

            verify(sessionService, never()).getOrCreateSession(any(), any(), any(), any());
            verify(agentSessionService, never()).setStatus(any(), any());
        }

        @Test
        void noAgentSession_whitelist_prAuthorNotInWhitelist_isIgnored() {
            // The whitelist is strict: being the PR author does not get a commenter past it.
            WebhookPayload authorPayload = buildPrCommentPayload(OWNER, REPO, PR_NUMBER, COMMENT_ID,
                    "@claude_bot please review");
            // PR author is "tom" (default), commenter is also "tom"
            // Whitelist does NOT contain "tom"

            Bot bot = createBot("bot", "claude_bot");
            bot.setUserWhitelist("alice, bob");
            Set<String> allowedSet = Set.of("alice", "bob");
            when(botService.getAllowedUsernames(bot)).thenReturn(allowedSet);
            when(botService.isUsernameInSet(eq(allowedSet), eq("tom"))).thenReturn(false);

            botWebhookService.handlePrComment(bot, authorPayload);

            verify(sessionService, never()).getOrCreateSession(any(), any(), any(), any());
            verify(agentSessionService, never()).getSessionByPr(any(), any(), any());
        }

        @Test
        void noAgentSession_whitelist_nonAuthorInWhitelist_isAllowed() {
            // Whitelist configured and commenter is in whitelist (not PR author) → allowed.
            WebhookPayload whitelistedPayload = buildPrCommentPayload(OWNER, REPO, PR_NUMBER, COMMENT_ID,
                    "@claude_bot please review");
            whitelistedPayload.getComment().getUser().setLogin("alice");
            whitelistedPayload.getSender().setLogin("alice");
            // PR author is "tom" (default), commenter "alice" is NOT the author but IS in whitelist

            when(agentSessionService.getSessionByIssue(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());
            when(agentSessionService.getSessionByPr(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());

            Bot bot = createBot("bot", "claude_bot");
            bot.setUserWhitelist("alice, bob");
            Set<String> allowedSet = Set.of("alice", "bob");
            when(botService.getAllowedUsernames(bot)).thenReturn(allowedSet);
            when(botService.isUsernameInSet(eq(allowedSet), eq("alice"))).thenReturn(true);

            botWebhookService.handlePrComment(bot, whitelistedPayload);

            // Whitelisted user is allowed even though not the PR author
            verify(sessionService).getOrCreateSession(OWNER, REPO, PR_NUMBER, "system-prompt:1");
        }

        @Test
        void noAgentSession_botWithoutReviewWorkflow_doesNotFallIntoCodeReview() {
            // Bot only has e2e-test configured (no review). An unrecognised comment must
            // NOT trigger the code-review path — instead the bot replies that it does
            // not understand the command.
            when(agentSessionService.getSessionByIssue(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());
            when(agentSessionService.getSessionByPr(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());

            Bot bot = createBotWithWorkflows("e2e-bot", "claude_bot",
                    List.of("e2e-test"));

            botWebhookService.handlePrComment(bot, prCommentPayload);

            // Code-review path MUST NOT be entered
            verify(sessionService, never()).getOrCreateSession(any(), any(), any(), any());
            // Unrecognised-command reply MUST be posted
            verify(repositoryApiClient).postPullRequestComment(eq(OWNER), eq(REPO), eq(PR_NUMBER),
                    ArgumentMatchers.contains("did not understand"));
        }

        @Test
        void unrecognisedCommandReply_usesProviderMentionNameOverBotUsername() {
            when(agentSessionService.getSessionByIssue(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());
            when(agentSessionService.getSessionByPr(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());
            Mockito.doReturn(Optional.of("AI Bot")).when(repositoryPlatform).getBotMentionName();

            Bot bot = createBotWithWorkflows("e2e-bot", "claude_bot",
                    List.of("e2e-test"));

            botWebhookService.handlePrComment(bot, prCommentPayload);

            ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
            verify(repositoryApiClient).postPullRequestComment(eq(OWNER), eq(REPO), eq(PR_NUMBER), body.capture());
            assertThat(body.getValue()).contains("`@AI Bot rerun-tests`").doesNotContain("@claude_bot");
        }

        @Test
        void unrecognisedCommandReply_providerMentionLookupFails_stillPostsWithNeutralName() {
            when(agentSessionService.getSessionByIssue(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());
            when(agentSessionService.getSessionByPr(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());
            Mockito.doThrow(new IllegalStateException("401")).when(repositoryPlatform).getBotMentionName();

            Bot bot = createBotWithWorkflows("e2e-bot", "claude_bot",
                    List.of("e2e-test"));

            botWebhookService.handlePrComment(bot, prCommentPayload);

            ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
            verify(repositoryApiClient).postPullRequestComment(eq(OWNER), eq(REPO), eq(PR_NUMBER), body.capture());
            assertThat(body.getValue()).contains("`@bot rerun-tests`").doesNotContain("@claude_bot");
        }

        @Test
        void unrecognisedCommandReply_withoutProviderMentionName_usesTheAccountsUsername() {
            when(agentSessionService.getSessionByIssue(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());
            when(agentSessionService.getSessionByPr(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());
            Mockito.doReturn(Optional.empty()).when(repositoryPlatform).getBotMentionName();

            Bot bot = createBotWithWorkflows("e2e-bot", "claude_bot",
                    List.of("e2e-test"));
            // The token's account, not the integration's configured username, names the bot.
            when(repositoryApiClient.getAuthenticatedUser(any()))
                    .thenReturn(new RepositoryUser("id-1", "token_account", null, null, null));

            botWebhookService.handlePrComment(bot, prCommentPayload);

            ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
            verify(repositoryApiClient).postPullRequestComment(eq(OWNER), eq(REPO), eq(PR_NUMBER), body.capture());
            assertThat(body.getValue()).contains("`@token_account rerun-tests`").doesNotContain("@claude_bot");
        }

        @Test
        void unrecognisedCommandReply_botWithResponseLanguage_isWrittenInThatLanguage() {
            when(agentSessionService.getSessionByIssue(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());
            when(agentSessionService.getSessionByPr(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());
            Mockito.doReturn(Optional.of("AI Bot")).when(repositoryPlatform).getBotMentionName();

            Bot bot = createBotWithWorkflows("e2e-bot", "claude_bot",
                    List.of("e2e-test"));
            bot.setLanguage("pl");

            botWebhookService.handlePrComment(bot, prCommentPayload);

            ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
            verify(repositoryApiClient).postPullRequestComment(eq(OWNER), eq(REPO), eq(PR_NUMBER), body.capture());
            assertThat(body.getValue())
                    .startsWith("🤖 " + BotLanguages.text("pl", "prWorkflow.unknownCommand.title") + "\n\n"
                            + BotLanguages.text("pl", "prWorkflow.unknownCommand.reviewNotConfigured") + "\n\n"
                            + BotLanguages.text("pl", "prWorkflow.unknownCommand.available") + "\n")
                    .contains("- `@AI Bot rerun-tests` — "
                            + BotLanguages.text("pl", "prWorkflow.unknownCommand.rerunTests") + "\n")
                    .contains("- `@AI Bot regenerate-tests [feedback]` — "
                            + BotLanguages.text("pl", "prWorkflow.unknownCommand.regenerateTests") + "\n")
                    .doesNotContain("did not understand", "Available commands", "re-run the most recent");
        }

        @Test
        void noAgentSession_botWithReviewWorkflow_stillRoutesToCodeReview() {
            // Sanity: an explicit configuration that DOES include review keeps the
            // existing code-review behaviour.
            when(agentSessionService.getSessionByIssue(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());
            when(agentSessionService.getSessionByPr(OWNER, REPO, PR_NUMBER))
                    .thenReturn(Optional.empty());

            Bot bot = createBotWithWorkflows("review-bot", "claude_bot",
                    List.of("review", "e2e-test"));

            botWebhookService.handlePrComment(bot, prCommentPayload);

            verify(sessionService).getOrCreateSession(OWNER, REPO, PR_NUMBER, "system-prompt:1");
            verify(repositoryApiClient, never()).postPullRequestComment(any(), any(), any(),
                    ArgumentMatchers.contains("did not understand"));
        }
    }

    // ---------------------------------------------------------------
    // handleInlineComment — agentic-review routing
    // ---------------------------------------------------------------

    @Test
    void inlineComment_agenticReviewEnabled_dispatchesClarification() {
        Bot bot = createBotWithWorkflows("agentic-bot", "claude_bot",
                List.of("agentic-review"));
        WebhookPayload payload = buildInlineCommentPayload("Test", "my-repo", 140L,
                1055L, "Why did you change this line?");

        botWebhookService.handleInlineComment(bot, payload);

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> hints = ArgumentCaptor.forClass(Map.class);
        verify(prWorkflowOrchestrator).run(eq(bot), eq(payload), key.capture(), hints.capture());
        assertThat(key.getValue()).isEqualTo(AgentReviewWorkflow.KEY);
        assertThat(hints.getValue())
                .containsKey(PrWorkflowContext.HINT_AGENTIC_REVIEW_CLARIFICATION);
    }

    @Test
    void inlineComment_agenticReviewEnabled_includesPathInClarification() {
        Bot bot = createBotWithWorkflows("agentic-bot", "claude_bot",
                List.of("agentic-review"));
        WebhookPayload payload = buildInlineCommentPayload("Test", "my-repo", 140L,
                1055L, "Is this correct?");
        payload.getComment().setPath("src/main/java/Foo.java");

        botWebhookService.handleInlineComment(bot, payload);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> hints = ArgumentCaptor.forClass(Map.class);
        verify(prWorkflowOrchestrator).run(eq(bot), eq(payload),
                eq(AgentReviewWorkflow.KEY), hints.capture());
        assertThat(hints.getValue())
                .containsEntry(PrWorkflowContext.HINT_AGENTIC_REVIEW_CLARIFICATION,
                        "Regarding `src/main/java/Foo.java`: Is this correct?");
    }

    @Test
    void inlineComment_reviewEnabledOnly_dispatchesReviewWorkflow() {
        Bot bot = createBotWithWorkflows("review-bot", "claude_bot",
                List.of("review"));
        WebhookPayload payload = buildInlineCommentPayload("Test", "my-repo", 140L,
                1055L, "Why is this here?");

        botWebhookService.handleInlineComment(bot, payload);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> hints = ArgumentCaptor.forClass(Map.class);
        verify(prWorkflowOrchestrator).run(eq(bot), eq(payload),
                eq(ReviewWorkflow.KEY), hints.capture());
        assertThat(hints.getValue())
                .containsEntry(ReviewWorkflow.HINT_REVIEW_ACTION,
                        ReviewWorkflow.ACTION_INLINE_COMMENT);
    }

    @Test
    void inlineComment_bothEnabled_prefersAgenticReview() {
        Bot bot = createBotWithWorkflows("both-bot", "claude_bot",
                List.of("review", "agentic-review"));
        WebhookPayload payload = buildInlineCommentPayload("Test", "my-repo", 140L,
                1055L, "Please explain this change");

        botWebhookService.handleInlineComment(bot, payload);

        verify(prWorkflowOrchestrator).run(eq(bot), eq(payload),
                eq(AgentReviewWorkflow.KEY), any());
        verify(prWorkflowOrchestrator, never()).run(eq(bot), eq(payload),
                eq(ReviewWorkflow.KEY), any());
    }

    @Test
    void inlineComment_neitherEnabled_ignored() {
        Bot bot = createBotWithWorkflows("e2e-bot", "claude_bot",
                List.of("e2e-test"));
        WebhookPayload payload = buildInlineCommentPayload("Test", "my-repo", 140L,
                1055L, "Why?");

        botWebhookService.handleInlineComment(bot, payload);

        verify(prWorkflowOrchestrator, never()).run(any(), any(), any(), any());
    }

    @Test
    void inlineComment_noWorkflowConfiguration_fallsBackToLegacyReviewOnly() {
        Bot bot = createBot("legacy-bot", "claude_bot");
        WebhookPayload payload = buildInlineCommentPayload("Test", "my-repo", 140L,
                1055L, "Why?");

        botWebhookService.handleInlineComment(bot, payload);

        verify(prWorkflowOrchestrator).run(eq(bot), eq(payload),
                eq(ReviewWorkflow.KEY), any());
        verify(prWorkflowOrchestrator, never()).run(eq(bot), eq(payload),
                eq(AgentReviewWorkflow.KEY), any());
    }

    @Test
    void inlineComment_fromSomeoneOtherThanTheAuthor_isAnswered() {
        Bot bot = createBotWithWorkflows("agentic-bot", "claude_bot",
                List.of("agentic-review"));
        WebhookPayload payload = buildInlineCommentPayload("Test", "my-repo", 140L,
                1055L, "Why?");
        payload.getComment().getUser().setLogin("stranger");
        payload.getSender().setLogin("stranger");

        botWebhookService.handleInlineComment(bot, payload);

        verify(prWorkflowOrchestrator).run(eq(bot), eq(payload), eq(AgentReviewWorkflow.KEY), any());
    }

    @Test
    void inlineComment_fromSomeoneNotOnTheWhitelist_isIgnored() {
        Bot bot = createBotWithWorkflows("agentic-bot", "claude_bot",
                List.of("agentic-review"));
        WebhookPayload payload = buildInlineCommentPayload("Test", "my-repo", 140L,
                1055L, "Why?");
        payload.getComment().getUser().setLogin("stranger");
        payload.getSender().setLogin("stranger");
        when(botService.getAllowedUsernames(bot)).thenReturn(Set.of("maintainer"));

        botWebhookService.handleInlineComment(bot, payload);

        verify(prWorkflowOrchestrator, never()).run(any(), any(), any(), any());
    }

    // ---------------------------------------------------------------
    // handleReviewSubmitted — agentic-review routing
    // ---------------------------------------------------------------

    @Test
    void reviewSubmitted_agenticReviewEnabled_dispatchesClarification() {
        Bot bot = createBotWithWorkflows("agentic-bot", "claude_bot",
                List.of("agentic-review"));
        WebhookPayload payload = buildReviewSubmittedPayload("Test", "my-repo", 140L,
                "@claude_bot I reviewed your changes. Can you explain the error handling strategy?");

        botWebhookService.handleReviewSubmitted(bot, payload);

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> hints = ArgumentCaptor.forClass(Map.class);
        verify(prWorkflowOrchestrator).run(eq(bot), eq(payload), key.capture(), hints.capture());
        assertThat(key.getValue()).isEqualTo(AgentReviewWorkflow.KEY);
        assertThat(hints.getValue())
                .containsEntry(PrWorkflowContext.HINT_AGENTIC_REVIEW_CLARIFICATION,
                        "@claude_bot I reviewed your changes. Can you explain the error handling strategy?");
    }

    @Test
    void reviewSubmitted_reviewEnabledOnly_dispatchesReviewWorkflow() {
        Bot bot = createBotWithWorkflows("review-bot", "claude_bot",
                List.of("review"));
        WebhookPayload payload = buildReviewSubmittedPayload("Test", "my-repo", 140L,
                "Looks good overall.");

        botWebhookService.handleReviewSubmitted(bot, payload);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> hints = ArgumentCaptor.forClass(Map.class);
        verify(prWorkflowOrchestrator).run(eq(bot), eq(payload),
                eq(ReviewWorkflow.KEY), hints.capture());
        assertThat(hints.getValue())
                .containsEntry(ReviewWorkflow.HINT_REVIEW_ACTION,
                        ReviewWorkflow.ACTION_REVIEW_SUBMITTED);
    }

    @Test
    void reviewSubmitted_neitherEnabled_ignored() {
        Bot bot = createBotWithWorkflows("e2e-bot", "claude_bot",
                List.of("e2e-test"));
        WebhookPayload payload = buildReviewSubmittedPayload("Test", "my-repo", 140L,
                "Feedback here.");

        botWebhookService.handleReviewSubmitted(bot, payload);

        verify(prWorkflowOrchestrator, never()).run(any(), any(), any(), any());
    }

    @Test
    void reviewSubmitted_noReviewBody_agenticReviewIgnored() {
        Bot bot = createBotWithWorkflows("agentic-bot", "claude_bot",
                List.of("agentic-review"));
        WebhookPayload payload = buildReviewSubmittedPayload("Test", "my-repo", 140L, null);

        botWebhookService.handleReviewSubmitted(bot, payload);

        verify(prWorkflowOrchestrator, never()).run(any(), any(), any(), any());
    }

    @Test
    void reviewSubmitted_bodyWithoutBotMention_agenticReviewIgnored() {
        Bot bot = createBotWithWorkflows("agentic-bot", "claude_bot",
                List.of("agentic-review"));
        WebhookPayload payload = buildReviewSubmittedPayload("Test", "my-repo", 140L,
                "LGTM, approving this from another reviewer.");

        botWebhookService.handleReviewSubmitted(bot, payload);

        verify(prWorkflowOrchestrator, never()).run(any(), any(), any(), any());
    }

    @Test
    void reviewSubmitted_noWorkflowConfiguration_fallsBackToLegacyReviewOnly() {
        Bot bot = createBot("legacy-bot", "claude_bot");
        WebhookPayload payload = buildReviewSubmittedPayload("Test", "my-repo", 140L,
                "Feedback here.");

        botWebhookService.handleReviewSubmitted(bot, payload);

        verify(prWorkflowOrchestrator).run(eq(bot), eq(payload),
                eq(ReviewWorkflow.KEY), any());
        verify(prWorkflowOrchestrator, never()).run(eq(bot), eq(payload),
                eq(AgentReviewWorkflow.KEY), any());
    }

    // ---- helpers ----

    // ---------- Outgoing-webhook events for issue assignment ----------

    @Test
    void issueAssignment_publishesStartedAndCompletedEventsOnSuccess() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssuePayload("Test", "my-repo", 12L, "Vague issue", "Do something");
        AgentSession session = new AgentSession("Test", "my-repo", 12L, "Vague issue");

        when(repositoryPlatformFactory.getApiClient(any())).thenReturn(repositoryApiClient);
        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.empty());
        when(repositoryApiClient.getIssueDetails("Test", "my-repo", 12L))
                .thenReturn(ISSUE_BY_TOM);
        when(agentSessionService.createSession("Test", "my-repo", 12L, "Vague issue",
                AgentSession.AgentSessionType.WRITER, "tom")).thenReturn(session);
        when(repositoryApiClient.getDefaultBranch("Test", "my-repo")).thenReturn("main");
        when(workspaceService.prepareWorkspace(
                eq(repositoryPlatform), eq("Test"), eq("my-repo"), eq("main"), any()))
                .thenReturn(WorkspaceResult.success(Workspace.unmanaged(Path.of("/tmp/writer-test-workspace"))));
        when(repositoryApiClient.getRepositoryTree("Test", "my-repo", "main")).thenReturn(List.of());
        when(agentSessionService.toAiMessages(session)).thenReturn(List.of());
        when(aiClient.chat(any(), any(), eq(List.of()), startsWith("Writer prompt"), eq(4096))).thenReturn(ChatTurn.text("""
                {"qualityAssessment":"ok","revisedIssueDraft":"## Goal\\nDo something testable","assumptions":[],"openQuestions":[],"readyToCreate":true}
                """));
        when(repositoryApiClient.createIssue(eq("Test"), eq("my-repo"), eq("AI Created Issue: Vague issue"), any()))
                .thenReturn(99L);

        botWebhookService.handleIssueAssigned(bot, payload);

        var order = inOrder(eventHookPublisher);
        order.verify(eventHookPublisher).publish(
                eq(EventHookEventType.ISSUE_ASSIGNMENT_STARTED),
                eq(bot), eq("Test"), eq("my-repo"), isNull(), eq(12L),
                argThat(data -> Long.valueOf(12L).equals(data.get("issueNumber"))
                        && "Vague issue".equals(data.get("issueTitle"))));
        order.verify(eventHookPublisher).publish(
                eq(EventHookEventType.ISSUE_ASSIGNMENT_COMPLETED),
                eq(bot), eq("Test"), eq("my-repo"), isNull(), eq(12L),
                argThat(data -> Long.valueOf(12L).equals(data.get("issueNumber"))
                        && !data.containsKey("error")));
    }

    @Test
    void issueAssignment_publishesStartedAndFailedEventsOnException() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssuePayload("Test", "my-repo", 12L, "Vague issue", "Do something");

        when(repositoryPlatformFactory.getPlatform(any())).thenThrow(new RuntimeException("gitea down"));

        botWebhookService.handleIssueAssigned(bot, payload);

        var order = inOrder(eventHookPublisher);
        order.verify(eventHookPublisher).publish(
                eq(EventHookEventType.ISSUE_ASSIGNMENT_STARTED),
                eq(bot), eq("Test"), eq("my-repo"), isNull(), eq(12L), anyMap());
        order.verify(eventHookPublisher).publish(
                eq(EventHookEventType.ISSUE_ASSIGNMENT_FAILED),
                eq(bot), eq("Test"), eq("my-repo"), isNull(), eq(12L),
                argThat(data -> "gitea down".equals(data.get("error"))));
        verify(eventHookPublisher, never()).publish(
                eq(EventHookEventType.ISSUE_ASSIGNMENT_COMPLETED),
                any(), any(), any(), any(), any(), anyMap());
    }

    @Test
    void issueAssignment_publishesNothingWhenCallerNotAllowed() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        WebhookPayload payload = buildIssuePayload("Test", "my-repo", 12L, "Vague issue", "Do something");

        when(botService.getAllowedUsernames(bot)).thenReturn(Set.of("someone-else"));
        when(botService.isUsernameInSet(any(), any())).thenReturn(false);

        botWebhookService.handleIssueAssigned(bot, payload);

        verify(eventHookPublisher, never()).publish(any(), any(), any(), any(), any(), any(), anyMap());
    }

    // ---- issue creation ----

    @Test
    void writerBot_runOnIssueCreation_issueCreatedStartsWorkflow() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        bot.setRunOnIssueCreation(true);
        WebhookPayload payload = buildIssueCreationPayload("Test", "my-repo", 12L, "Vague issue", "Do something");
        AgentSession session = new AgentSession("Test", "my-repo", 12L, "Vague issue");

        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.empty());
        when(repositoryApiClient.getIssueDetails("Test", "my-repo", 12L))
                .thenReturn(ISSUE_BY_TOM);
        when(agentSessionService.createSession("Test", "my-repo", 12L, "Vague issue",
                AgentSession.AgentSessionType.WRITER, "tom")).thenReturn(session);
        when(repositoryApiClient.getDefaultBranch("Test", "my-repo")).thenReturn("main");
        when(workspaceService.prepareWorkspace(
                eq(repositoryPlatform), eq("Test"), eq("my-repo"), eq("main"), any()))
                .thenReturn(WorkspaceResult.success(Workspace.unmanaged(Path.of("/tmp/writer-test-workspace"))));
        when(repositoryApiClient.getRepositoryTree("Test", "my-repo", "main")).thenReturn(List.of());
        when(agentSessionService.toAiMessages(session)).thenReturn(List.of());
        when(aiClient.chat(any(), any(), eq(List.of()), startsWith("Writer prompt"), eq(4096))).thenReturn(ChatTurn.text("""
                {"qualityAssessment":"ok","revisedIssueDraft":"## Goal\\nDo something testable","assumptions":[],"openQuestions":[],"readyToCreate":true}
                """));
        when(repositoryApiClient.createIssue(eq("Test"), eq("my-repo"), eq("AI Created Issue: Vague issue"), any()))
                .thenReturn(99L);

        botWebhookService.handleIssueCreated(bot, payload);

        verify(repositoryApiClient).createIssue(eq("Test"), eq("my-repo"),
                eq("AI Created Issue: Vague issue"), ArgumentMatchers.contains("Originates from #12"));
        verify(agentSessionService).setGeneratedIssueNumber(session, 99L);
    }

    @Test
    void writerBot_runOnIssueCreationDisabled_issueCreatedIgnored() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        // runOnIssueCreation defaults to false
        WebhookPayload payload = buildIssueCreationPayload("Test", "my-repo", 12L, "Vague issue", "Do something");

        botWebhookService.handleIssueCreated(bot, payload);

        verify(agentSessionService, never()).getSessionByIssue(any(), any(), any());
        verify(repositoryApiClient, never()).createIssue(any(), any(), any(), any());
    }

    @Test
    void issueCreated_botAccountUnresolvable_recordsErrorAndRunsNoWorkflow() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        bot.setRunOnIssueCreation(true);
        when(repositoryApiClient.getAuthenticatedUser(any())).thenThrow(new IllegalStateException("provider down"));
        WebhookPayload payload = buildIssueCreationPayload("Test", "my-repo", 12L, "Vague issue", "Do something");

        botWebhookService.handleIssueCreated(bot, payload);

        // Without the bot's account there is no assignee to hand the workflows.
        verify(botService).recordError(eq(bot), ArgumentMatchers.contains("provider down"));
        verify(agentSessionService, never()).getSessionByIssue(any(), any(), any());
        verify(repositoryApiClient, never()).createIssue(any(), any(), any(), any());
    }

    @Test
    void issueCreation_publishesStartedAndCompletedEventsOnSuccess() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        bot.setRunOnIssueCreation(true);
        WebhookPayload payload = buildIssueCreationPayload("Test", "my-repo", 12L, "Vague issue", "Do something");
        AgentSession session = new AgentSession("Test", "my-repo", 12L, "Vague issue");

        when(aiClientFactory.getClient(any())).thenReturn(aiClient);
        when(agentSessionService.getSessionByIssue("Test", "my-repo", 12L)).thenReturn(Optional.empty());
        when(repositoryApiClient.getIssueDetails("Test", "my-repo", 12L))
                .thenReturn(ISSUE_BY_TOM);
        when(agentSessionService.createSession("Test", "my-repo", 12L, "Vague issue",
                AgentSession.AgentSessionType.WRITER, "tom")).thenReturn(session);
        when(repositoryApiClient.getDefaultBranch("Test", "my-repo")).thenReturn("main");
        when(workspaceService.prepareWorkspace(
                eq(repositoryPlatform), eq("Test"), eq("my-repo"), eq("main"), any()))
                .thenReturn(WorkspaceResult.success(Workspace.unmanaged(Path.of("/tmp/writer-test-workspace"))));
        when(repositoryApiClient.getRepositoryTree("Test", "my-repo", "main")).thenReturn(List.of());
        when(agentSessionService.toAiMessages(session)).thenReturn(List.of());
        when(aiClient.chat(any(), any(), eq(List.of()), startsWith("Writer prompt"), eq(4096))).thenReturn(ChatTurn.text("""
                {"qualityAssessment":"ok","revisedIssueDraft":"## Goal\\nDo something testable","assumptions":[],"openQuestions":[],"readyToCreate":true}
                """));
        when(repositoryApiClient.createIssue(eq("Test"), eq("my-repo"), eq("AI Created Issue: Vague issue"), any()))
                .thenReturn(99L);

        botWebhookService.handleIssueCreated(bot, payload);

        var order = inOrder(eventHookPublisher);
        order.verify(eventHookPublisher).publish(
                eq(EventHookEventType.ISSUE_ASSIGNMENT_STARTED),
                eq(bot), eq("Test"), eq("my-repo"), isNull(), eq(12L),
                argThat(data -> Long.valueOf(12L).equals(data.get("issueNumber"))
                        && "Vague issue".equals(data.get("issueTitle"))));
        order.verify(eventHookPublisher).publish(
                eq(EventHookEventType.ISSUE_ASSIGNMENT_COMPLETED),
                eq(bot), eq("Test"), eq("my-repo"), isNull(), eq(12L),
                argThat(data -> Long.valueOf(12L).equals(data.get("issueNumber"))
                        && !data.containsKey("error")));
    }

    @Test
    void issueCreation_publishesNothingWhenCallerNotAllowed() {
        Bot bot = createBot("writer", "writer_bot");
        makeWriterBot(bot);
        bot.setRunOnIssueCreation(true);
        WebhookPayload payload = buildIssueCreationPayload("Test", "my-repo", 12L, "Vague issue", "Do something");

        when(botService.getAllowedUsernames(bot)).thenReturn(Set.of("someone-else"));
        when(botService.isUsernameInSet(any(), any())).thenReturn(false);

        botWebhookService.handleIssueCreated(bot, payload);

        verify(eventHookPublisher, never()).publish(any(), any(), any(), any(), any(), any(), anyMap());
    }

    @Nested
    class LearningCommandTests {

        private WebhookPayload feedbackPayload() {
            return buildPrCommentPayload("Test", "my-repo", 140L, 1055L,
                    "@claude_bot feedback O1234 useful");
        }

        @Test
        void handledCommandIsReportedAsConsumed() {
            WebhookPayload payload = feedbackPayload();
            when(feedbackCommandHandler.tryHandle(any(), any(), any(), any())).thenReturn(true);

            assertTrue(botWebhookService.tryHandleLearningCommand(createBot("bot", "claude_bot"), payload,
                    PullRequestCommentKind.PR_COMMENT,
                    "@AI_Bot"));

            verify(feedbackCommandHandler).tryHandle(any(), eq(payload),
                    eq(PullRequestCommentKind.PR_COMMENT),
                    eq("@AI_Bot"));
        }

        @Test
        void ordinaryCommentIsNotConsumed() {
            when(feedbackCommandHandler.tryHandle(any(), any(), any(), any())).thenReturn(false);
            when(learningCommandHandler.tryHandle(any(), any(), any(), any())).thenReturn(false);

            assertFalse(botWebhookService.tryHandleLearningCommand(createBot("bot", "claude_bot"),
                    feedbackPayload(),
                    PullRequestCommentKind.PR_COMMENT, null));
        }

        @Test
        void aLessonCommandIsConsumedThroughTheSameSeam() {
            WebhookPayload payload = buildPrCommentPayload("Test", "my-repo", 140L, 1056L,
                    "@claude_bot learning activate L17@1");
            when(feedbackCommandHandler.tryHandle(any(), any(), any(), any())).thenReturn(false);
            when(learningCommandHandler.tryHandle(any(), any(), any(), any())).thenReturn(true);

            assertTrue(botWebhookService.tryHandleLearningCommand(createBot("bot", "claude_bot"),
                    payload, PullRequestCommentKind.INLINE_COMMENT, "@AI_Bot"));

            verify(learningCommandHandler).tryHandle(any(), eq(payload),
                    eq(PullRequestCommentKind.INLINE_COMMENT), eq("@AI_Bot"));
        }

        @Test
        void aCommentWithAFeedbackCommandAlsoReachesTheLessonHandler() {
            when(feedbackCommandHandler.tryHandle(any(), any(), any(), any())).thenReturn(true);

            assertTrue(botWebhookService.tryHandleLearningCommand(createBot("bot", "claude_bot"),
                    feedbackPayload(), PullRequestCommentKind.PR_COMMENT, null));

            verify(learningCommandHandler).tryHandle(any(), any(), any(), any());
        }

        @Test
        void aFailingLessonCommandIsStillConsumed() {
            when(feedbackCommandHandler.tryHandle(any(), any(), any(), any())).thenReturn(false);
            when(learningCommandHandler.tryHandle(any(), any(), any(), any()))
                    .thenThrow(new IllegalStateException("lesson store unavailable"));

            assertTrue(botWebhookService.tryHandleLearningCommand(createBot("bot", "claude_bot"),
                    feedbackPayload(), PullRequestCommentKind.PR_COMMENT, null));
        }

        @Test
        void aFailingLearningCommandIsStillConsumed() {
            when(feedbackCommandHandler.tryHandle(any(), any(), any(), any()))
                    .thenThrow(new IllegalStateException("feedback store unavailable"));

            // Falling through would forward feedback text into an AI conversation.
            assertTrue(botWebhookService.tryHandleLearningCommand(createBot("bot", "claude_bot"),
                    feedbackPayload(),
                    PullRequestCommentKind.PR_COMMENT, null));
        }
    }

    private Bot createBot(String name, String username) {
        // The platform reports the bot's account under the same username.
        lenient().when(repositoryApiClient.getAuthenticatedUser(any()))
                .thenReturn(new RepositoryUser("id-" + username, username, null, null, null));
        Bot bot = new Bot();
        bot.setName(name);
        GitIntegration gitIntegration = new GitIntegration();
        gitIntegration.setName("test-git");
        bot.setGitIntegration(gitIntegration);
        // A bot always has an AI integration (not nullable); the audit trigger reads its name.
        AiIntegration aiIntegration = new AiIntegration();
        aiIntegration.setName("test-ai");
        bot.setAiIntegration(aiIntegration);
        SystemPrompt systemPrompt = new SystemPrompt();
        systemPrompt.setId(1L);
        systemPrompt.setReviewSystemPrompt("Review prompt");
        systemPrompt.setReviewAgentSystemPrompt("Review-Agent prompt");
        systemPrompt.setIssueAgentSystemPrompt("Agent prompt");
        systemPrompt.setWriterAgentSystemPrompt("Writer prompt");
        bot.setSystemPrompt(systemPrompt);
        bot.setIssueWorkflowConfiguration(codingIssueConfiguration);
        return bot;
    }

    private static WebhookPayload openedPrPayload() {
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        repository.setName("my-repo");
        WebhookPayload.Owner owner = new WebhookPayload.Owner();
        owner.setLogin("Test");
        repository.setOwner(owner);
        payload.setRepository(repository);
        WebhookPayload.PullRequest pullRequest = new WebhookPayload.PullRequest();
        pullRequest.setNumber(42L);
        payload.setPullRequest(pullRequest);
        return payload;
    }

    /**
     * Simulates a migrated former-WRITER bot: writer-equivalent issue
     * workflow configuration plus the seeded empty PR configuration
     * ({@code No PR workflows}) that keeps the bot silent on PR events.
     */
    private void makeWriterBot(Bot bot) {
        bot.setIssueWorkflowConfiguration(writerIssueConfiguration);
        bot.setWorkflowConfiguration(emptyPrConfiguration);
    }

    private WorkflowConfiguration namedConfiguration(
            Long id, String name) {
        WorkflowConfiguration cfg =
                new WorkflowConfiguration();
        cfg.setId(id);
        cfg.setName(name);
        return cfg;
    }

    /**
     * Builds a Bot with an explicit {@link org.remus.giteabot.prworkflow.config.entity.WorkflowConfiguration}
     * whose enabled keys are stubbed on {@link #workflowSelectionService}. Used to verify
     * the workflow-guard logic in {@code BotWebhookService} which must refuse to fall
     * into the code-review path when the {@code review} workflow is not enabled.
     */
    private Bot createBotWithWorkflows(String name, String username,
                                       List<String> enabledWorkflowKeys) {
        Bot bot = createBot(name, username);
        WorkflowConfiguration cfg =
                new WorkflowConfiguration();
        cfg.setId(42L);
        cfg.setName(name + "-cfg");
        bot.setWorkflowConfiguration(cfg);
        lenient().when(workflowSelectionService.enabledWorkflowKeys(42L))
                .thenReturn(enabledWorkflowKeys);
        return bot;
    }

    private WebhookPayload.Owner owner(String login) {
        WebhookPayload.Owner owner = new WebhookPayload.Owner();
        owner.setLogin(login);
        return owner;
    }


    private AgentSession agentSession(String owner, String repo, long issueNumber) {
        AgentSession s = new AgentSession(owner, repo, issueNumber, "test issue");
        s.setPrNumber(issueNumber); // PR created from this issue
        return s;
    }

    /**
     * Builds a {@link WebhookPayload} that simulates a comment on a PR discussion thread,
     * matching the Gitea webhook structure observed in production.
     */
    private WebhookPayload buildPrCommentPayload(String owner, String repo,
                                                  long prNumber, long commentId,
                                                  String commentBody) {
        WebhookPayload payload = new WebhookPayload();

        // Sender
        WebhookPayload.Owner sender = new WebhookPayload.Owner();
        sender.setLogin("tom");
        payload.setSender(sender);

        // Repository
        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        repository.setName(repo);
        repository.setFullName(owner + "/" + repo);
        WebhookPayload.Owner repoOwner = new WebhookPayload.Owner();
        repoOwner.setLogin(owner);
        repository.setOwner(repoOwner);
        payload.setRepository(repository);

        // Issue (the PR as seen through Gitea's issue model)
        WebhookPayload.Issue issue = new WebhookPayload.Issue();
        issue.setNumber(prNumber);
        issue.setTitle("Some PR");
        issue.setBody("");
        WebhookPayload.IssuePullRequest issuePr = new WebhookPayload.IssuePullRequest();
        issuePr.setMerged(false);
        issue.setPullRequest(issuePr);
        payload.setIssue(issue);

        // Top-level pull_request (distinguishes PR comment from plain issue comment)
        WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
        pr.setNumber(prNumber);
        pr.setId(80L);
        pr.setState("open");
        pr.setUser(owner("tom"));
        WebhookPayload.Head head = new WebhookPayload.Head();
        head.setRef("feature/branch");
        pr.setHead(head);
        WebhookPayload.Head base = new WebhookPayload.Head();
        base.setRef("main");
        pr.setBase(base);
        payload.setPullRequest(pr);

        // Comment
        WebhookPayload.Comment comment = new WebhookPayload.Comment();
        comment.setId(CommentId.NumericCommentId.of(commentId));
        comment.setBody(commentBody);
        WebhookPayload.Owner commentUser = new WebhookPayload.Owner();
        commentUser.setLogin("tom");
        comment.setUser(commentUser);
        payload.setComment(comment);

        return payload;
    }

    private WebhookPayload buildIssueCreationPayload(String owner, String repo,
                                                     long issueNumber, String title, String body) {
        WebhookPayload payload = new WebhookPayload();

        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        repository.setName(repo);
        repository.setFullName(owner + "/" + repo);
        WebhookPayload.Owner repoOwner = new WebhookPayload.Owner();
        repoOwner.setLogin(owner);
        repository.setOwner(repoOwner);
        payload.setRepository(repository);

        WebhookPayload.Issue issue = new WebhookPayload.Issue();
        issue.setNumber(issueNumber);
        issue.setTitle(title);
        issue.setBody(body);
        payload.setIssue(issue);

        return payload;
    }

    private WebhookPayload buildIssuePayload(String owner, String repo,
                                             long issueNumber, String title, String body) {
        WebhookPayload payload = new WebhookPayload();

        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        repository.setName(repo);
        repository.setFullName(owner + "/" + repo);
        WebhookPayload.Owner repoOwner = new WebhookPayload.Owner();
        repoOwner.setLogin(owner);
        repository.setOwner(repoOwner);
        payload.setRepository(repository);

        WebhookPayload.Issue issue = new WebhookPayload.Issue();
        issue.setNumber(issueNumber);
        issue.setTitle(title);
        issue.setBody(body);
        // The id of the account createBot("…", "writer_bot") makes the platform report.
        issue.setAssignee(WebhookPayload.Owner.of("id-writer_bot", "writer_bot"));
        payload.setIssue(issue);

        return payload;
    }

    private WebhookPayload buildIssueCommentPayload(String owner, String repo,
                                                    long issueNumber, String title, String body,
                                                    String commenter, String commentBody) {
        WebhookPayload payload = buildIssuePayload(owner, repo, issueNumber, title, body);
        WebhookPayload.Comment comment = new WebhookPayload.Comment();
        comment.setId(CommentId.NumericCommentId.of(42L));
        comment.setBody(commentBody);
        WebhookPayload.Owner commentUser = new WebhookPayload.Owner();
        commentUser.setLogin(commenter);
        comment.setUser(commentUser);
        payload.setComment(comment);
        return payload;
    }

    /**
     * Builds a {@link WebhookPayload} that simulates an inline review comment
     * (a comment on a specific diff line). The commenter is the PR author.
     */
    private WebhookPayload buildInlineCommentPayload(String owner, String repo,
                                                      long prNumber, long commentId,
                                                      String commentBody) {
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.Owner sender = new WebhookPayload.Owner();
        sender.setLogin("tom");
        payload.setSender(sender);
        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        repository.setName(repo);
        repository.setFullName(owner + "/" + repo);
        WebhookPayload.Owner repoOwner = new WebhookPayload.Owner();
        repoOwner.setLogin(owner);
        repository.setOwner(repoOwner);
        payload.setRepository(repository);
        WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
        pr.setNumber(prNumber);
        pr.setId(80L);
        pr.setState("open");
        pr.setUser(owner("tom"));
        WebhookPayload.Head head = new WebhookPayload.Head();
        head.setRef("feature/branch");
        pr.setHead(head);
        WebhookPayload.Head base = new WebhookPayload.Head();
        base.setRef("main");
        pr.setBase(base);
        payload.setPullRequest(pr);
        WebhookPayload.Comment comment = new WebhookPayload.Comment();
        comment.setId(CommentId.NumericCommentId.of(commentId));
        comment.setBody(commentBody);
        WebhookPayload.Owner commentUser = new WebhookPayload.Owner();
        commentUser.setLogin("tom");
        comment.setUser(commentUser);
        payload.setComment(comment);
        return payload;
    }

    /**
     * Builds a {@link WebhookPayload} that simulates a review submission.
     */
    private WebhookPayload buildReviewSubmittedPayload(String owner, String repo,
                                                        long prNumber,
                                                        String reviewContent) {
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.Owner sender = new WebhookPayload.Owner();
        sender.setLogin("reviewer");
        payload.setSender(sender);
        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        repository.setName(repo);
        repository.setFullName(owner + "/" + repo);
        WebhookPayload.Owner repoOwner = new WebhookPayload.Owner();
        repoOwner.setLogin(owner);
        repository.setOwner(repoOwner);
        payload.setRepository(repository);
        WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
        pr.setNumber(prNumber);
        pr.setId(81L);
        pr.setState("open");
        pr.setUser(owner("tom"));
        WebhookPayload.Head head = new WebhookPayload.Head();
        head.setRef("feature/branch");
        pr.setHead(head);
        WebhookPayload.Head base = new WebhookPayload.Head();
        base.setRef("main");
        pr.setBase(base);
        payload.setPullRequest(pr);
        WebhookPayload.Review review = new WebhookPayload.Review();
        review.setId(200L);
        review.setType("commented");
        if (reviewContent != null) {
            review.setContent(reviewContent);
        }
        payload.setReview(review);
        return payload;
    }
}
