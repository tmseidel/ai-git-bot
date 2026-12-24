package org.remus.giteabot.prworkflow.deployment;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.config.PublicUrl;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.prworkflow.PrWorkflowRunService;
import org.remus.giteabot.prworkflow.config.DeploymentTargetService;
import org.remus.giteabot.prworkflow.config.entity.DeploymentTarget;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentRequest;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentResult;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentRevisions;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentStatus;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentStrategyType;
import org.remus.giteabot.prworkflow.entity.PrWorkflowRun;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DeploymentOrchestratorTest {

    private DeploymentStrategyRegistry registry;
    private DeploymentCallbackNotifier notifier;
    private PrWorkflowRunService runService;
    private DeploymentTargetService targetService;
    private DeploymentStrategy strategy;
    private DeploymentOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        registry = mock(DeploymentStrategyRegistry.class);
        notifier = mock(DeploymentCallbackNotifier.class);
        runService = mock(PrWorkflowRunService.class);
        targetService = mock(DeploymentTargetService.class);
        strategy = mock(DeploymentStrategy.class);
        orchestrator = new DeploymentOrchestrator(
                registry, notifier, runService, targetService, new PublicUrl("https://bot.acme.io"));
    }

    private PrWorkflowContext ctx(Bot bot) {
        PrWorkflowRun run = new PrWorkflowRun();
        run.setId(99L);
        run.setRepoOwner("acme");
        run.setRepoName("web");
        run.setPrNumber(7L);
        run.setCallbackSecret("cb");
        when(runService.getById(99L)).thenReturn(run);

        WebhookPayload.Head head = new WebhookPayload.Head();
        head.setSha("abc123");
        head.setRef("feature/x");
        WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
        pr.setNumber(7L);
        pr.setHead(head);
        WebhookPayload payload = new WebhookPayload();
        payload.setPullRequest(pr);
        return new PrWorkflowContext(bot, payload, 99L,
                (n, s) -> { /* stepAppender no-op */ },
                () -> false);
    }

    private Bot botWithTarget() {
        Bot bot = new Bot();
        bot.setName("review-bot");
        DeploymentTarget assigned = new DeploymentTarget();
        assigned.setId(5L);
        assigned.setStrategyType(DeploymentStrategyType.WEBHOOK);
        bot.setDeploymentTarget(assigned);

        DeploymentTarget decrypted = new DeploymentTarget();
        decrypted.setId(5L);
        decrypted.setStrategyType(DeploymentStrategyType.WEBHOOK);
        decrypted.setConfigJson("{\"webhookUrl\":\"https://ci\"}");
        decrypted.setTimeoutSeconds(30);
        when(targetService.findById(5L)).thenReturn(Optional.of(decrypted));
        when(registry.find(DeploymentStrategyType.WEBHOOK)).thenReturn(Optional.of(strategy));
        return bot;
    }

    @Test
    void rejectsBotWithoutTarget() {
        Bot bot = new Bot();
        bot.setName("x");
        DeploymentResult r = orchestrator.requestDeployment(ctx(bot));
        assertThat(r.status()).isEqualTo(DeploymentStatus.REJECTED);
        verify(runService, never()).markWaitingDeploy(anyLong(), any());
    }

    @Test
    void rejectsWhenTargetWasDeletedAfterBotLoad() {
        Bot bot = botWithTarget();
        when(targetService.findById(5L)).thenReturn(Optional.empty());
        DeploymentResult r = orchestrator.requestDeployment(ctx(bot));
        assertThat(r.status()).isEqualTo(DeploymentStatus.REJECTED);
        assertThat(r.errorMessage()).contains("no longer exists");
        verify(runService, never()).markWaitingDeploy(anyLong(), any());
    }

    @Test
    void readyResultDoesNotFlipThroughWaitingDeploy() {
        Bot bot = botWithTarget();
        when(strategy.trigger(any())).thenReturn(DeploymentResult.ready("https://prev", "{}"));
        DeploymentResult r = orchestrator.requestDeployment(ctx(bot));
        assertThat(r.status()).isEqualTo(DeploymentStatus.READY);
        verify(runService, never()).markWaitingDeploy(anyLong(), any());
        verify(runService).setPreviewUrl(99L, "https://prev");
    }

    @Test
    void rejectedResultLeavesRunInRunning() {
        Bot bot = botWithTarget();
        when(strategy.trigger(any())).thenReturn(DeploymentResult.rejected("config invalid"));
        DeploymentResult r = orchestrator.requestDeployment(ctx(bot));
        assertThat(r.status()).isEqualTo(DeploymentStatus.REJECTED);
        verify(runService, never()).markWaitingDeploy(anyLong(), any());
    }

    @Test
    void failedResultLeavesRunInRunning() {
        Bot bot = botWithTarget();
        when(strategy.trigger(any())).thenReturn(DeploymentResult.failed("boom", "{\"h\":1}"));
        DeploymentResult r = orchestrator.requestDeployment(ctx(bot));
        assertThat(r.status()).isEqualTo(DeploymentStatus.FAILED);
        // Critical: even though the strategy returned a non-null handleJson,
        // the orchestrator must NOT persist WAITING_DEPLOY for a terminal
        // trigger outcome.
        verify(runService, never()).markWaitingDeploy(anyLong(), any());
    }

    @Test
    void pendingResultPersistsWaitingDeployAndAwaitsCallback() throws Exception {
        Bot bot = botWithTarget();
        when(strategy.trigger(any())).thenReturn(DeploymentResult.pending("{\"h\":1}"));
        when(strategy.awaitsCallback()).thenReturn(true);
        when(notifier.awaitResult(eq(99L), anyLong())).thenReturn(
                new DeploymentCallbackNotifier.CallbackResult(
                        DeploymentStatus.READY, "https://prev", null));

        DeploymentResult r = orchestrator.requestDeployment(ctx(bot));

        assertThat(r.status()).isEqualTo(DeploymentStatus.READY);
        ArgumentCaptor<String> handleCap = ArgumentCaptor.forClass(String.class);
        verify(runService).markWaitingDeploy(eq(99L), handleCap.capture());
        assertThat(handleCap.getValue()).isEqualTo("{\"h\":1}");
        verify(runService).resumeFromDeploy(99L, "https://prev");
    }

    @Test
    void pendingResultTimesOutBecomesFailed() throws Exception {
        Bot bot = botWithTarget();
        when(strategy.trigger(any())).thenReturn(DeploymentResult.pending("{\"h\":1}"));
        when(strategy.awaitsCallback()).thenReturn(true);
        when(notifier.awaitResult(eq(99L), anyLong())).thenReturn(null);

        DeploymentResult r = orchestrator.requestDeployment(ctx(bot));

        assertThat(r.status()).isEqualTo(DeploymentStatus.FAILED);
        assertThat(r.errorMessage()).contains("Timed out");
        verify(runService).markWaitingDeploy(eq(99L), any());
    }

    @Test
    void pendingWithoutAwaitsCallbackReturnsPending() {
        Bot bot = botWithTarget();
        when(strategy.trigger(any())).thenReturn(DeploymentResult.pending("{\"h\":1}"));
        when(strategy.awaitsCallback()).thenReturn(false);
        DeploymentResult r = orchestrator.requestDeployment(ctx(bot));
        assertThat(r.status()).isEqualTo(DeploymentStatus.PENDING);
        verify(runService).markWaitingDeploy(eq(99L), any());
    }

    /**
     * A workflow-configured target runs next to the bot's own one: the explicit target is used
     * (not the bot's), and the request carries the pinned commits and the report upload URL.
     */
    @Test
    void explicitTargetOverloadPinsCommitsAndPassesTheReportUploadUrl() throws Exception {
        Bot bot = botWithTarget();
        DeploymentTarget cveTarget = new DeploymentTarget();
        cveTarget.setId(6L);
        cveTarget.setStrategyType(DeploymentStrategyType.CI_ACTION_CVE_REPORT);
        cveTarget.setConfigJson("{}");
        cveTarget.setTimeoutSeconds(900);
        when(targetService.findById(6L)).thenReturn(Optional.of(cveTarget));
        DeploymentStrategy cveStrategy = mock(DeploymentStrategy.class);
        when(registry.find(DeploymentStrategyType.CI_ACTION_CVE_REPORT)).thenReturn(Optional.of(cveStrategy));
        when(cveStrategy.trigger(any())).thenReturn(DeploymentResult.pending("{}"));
        when(cveStrategy.awaitsCallback()).thenReturn(false);

        DeploymentResult result = orchestrator.requestDeployment(ctx(bot), cveTarget,
                new DeploymentRevisions("feature/x", "head111", "develop"));

        assertThat(result.status()).isEqualTo(DeploymentStatus.PENDING);
        ArgumentCaptor<DeploymentRequest> captor = ArgumentCaptor.forClass(DeploymentRequest.class);
        verify(cveStrategy).trigger(captor.capture());
        var request = captor.getValue();
        assertThat(request.target().getId()).isEqualTo(6L);
        assertThat(request.sha()).isEqualTo("head111");
        assertThat(request.defaultBranch()).isEqualTo("develop");
        assertThat(request.reportUploadUrl()).isEqualTo("https://bot.acme.io/api/workflow-report/99/cb");
        verify(strategy, never()).trigger(any());
        verify(runService).markWaitingDeploy(eq(99L), eq("{}"));
        verify(notifier, never()).awaitResult(anyLong(), anyLong());
    }

    @Test
    void rejectsBeforeTriggeringWhenTheNeededPublicUrlIsMissing() {
        orchestrator = orchestratorWithoutPublicUrl();
        Bot bot = botWithTarget();
        when(strategy.needsPublicUrl(any())).thenReturn(true);

        DeploymentResult result = orchestrator.requestDeployment(ctx(bot));

        assertThat(result.status()).isEqualTo(DeploymentStatus.REJECTED);
        assertThat(result.errorMessage()).contains("APP_PUBLIC_URL");
        verify(strategy, never()).trigger(any());
        verify(runService, never()).markWaitingDeploy(anyLong(), any());
    }

    @Test
    void deploysWithoutPublicUrlWhenTheStrategyDoesNotNeedIt() {
        orchestrator = orchestratorWithoutPublicUrl();
        Bot bot = botWithTarget();
        when(strategy.trigger(any())).thenReturn(DeploymentResult.ready("https://prev", "{}"));

        DeploymentResult result = orchestrator.requestDeployment(ctx(bot));

        assertThat(result.status()).isEqualTo(DeploymentStatus.READY);
        ArgumentCaptor<DeploymentRequest> captor = ArgumentCaptor.forClass(DeploymentRequest.class);
        verify(strategy).trigger(captor.capture());
        assertThat(captor.getValue().callbackUrl()).isNull();
        assertThat(captor.getValue().reportUploadUrl()).isNull();
    }

    private DeploymentOrchestrator orchestratorWithoutPublicUrl() {
        return new DeploymentOrchestrator(registry, notifier, runService, targetService, new PublicUrl(""));
    }
}
