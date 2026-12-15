package org.remus.giteabot.prworkflow.cveimpact;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.prworkflow.PrWorkflowRunService;
import org.remus.giteabot.prworkflow.WorkflowCancelledException;
import org.remus.giteabot.prworkflow.config.DeploymentTargetService;
import org.remus.giteabot.prworkflow.config.entity.DeploymentTarget;
import org.remus.giteabot.prworkflow.cveimpact.model.CandidateSelection;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactReport;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactRow;
import org.remus.giteabot.prworkflow.cveimpact.model.FormalDecisionMode;
import org.remus.giteabot.prworkflow.deployment.DeploymentCallbackNotifier;
import org.remus.giteabot.prworkflow.deployment.DeploymentOrchestrator;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentResult;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentRevisions;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentStatus;
import org.remus.giteabot.prworkflow.deployment.model.DeploymentStrategyType;
import org.remus.giteabot.prworkflow.entity.PrWorkflowRun;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.prworkflow.model.PrWorkflowRunStatus;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.model.PostReviewAction;
import org.remus.giteabot.repository.model.PullRequestDetails;
import org.remus.giteabot.repository.model.RepositoryType;
import org.remus.giteabot.security.entity.SecurityScan;
import org.remus.giteabot.security.model.ImpactClassification;
import org.remus.giteabot.security.model.ImpactDecider;
import org.remus.giteabot.security.model.VulnerabilitySeverity;
import org.remus.giteabot.util.GlobSet;
import org.remus.giteabot.util.Globs;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.remus.giteabot.config.BotLanguages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The workflow flow against a stub repository client and simulated uploads (no AI client exists). */
class CveImpactServiceTest {

    private static final long RUN_ID = 42L;
    private static final String DIFF_CODE = "diff --git a/package-lock.json b/package-lock.json\n+x\n"
            + "diff --git a/README.md b/README.md\n+y\n";
    private static final CandidateSelection NO_CANDIDATES = new CandidateSelection(List.of(), List.of());
    private static final String DIFF_DOCS = "diff --git a/README.md b/README.md\n+y\n"
            + "diff --git a/docs/guide.md b/docs/guide.md\n+z\n";

    private RepositoryApiClient client;
    private DeploymentOrchestrator deploymentOrchestrator;
    private DeploymentTargetService targetService;
    private DeploymentCallbackNotifier notifier;
    private PrWorkflowRunService runService;
    private CveImpactRecorder recorder;
    private CveImpactAssessment assessment;
    private CveImpactService service;
    private Bot bot;
    private PrWorkflowRun run;
    private DeploymentTarget target;

    @BeforeEach
    void setUp() throws Exception {
        client = mock(RepositoryApiClient.class);
        deploymentOrchestrator = mock(DeploymentOrchestrator.class);
        targetService = mock(DeploymentTargetService.class);
        notifier = mock(DeploymentCallbackNotifier.class);
        runService = mock(PrWorkflowRunService.class);
        WorkspaceService workspaceService = mock(WorkspaceService.class);
        recorder = mock(CveImpactRecorder.class);
        assessment = mock(CveImpactAssessment.class);
        when(assessment.assess(any())).thenReturn(new CveImpactAssessment.Outcome(0, 0, 0, false));
        service = new CveImpactService(client, deploymentOrchestrator, targetService, notifier, runService,
                workspaceService, recorder, assessment);
        service.setWaitSliceMillis(20);

        bot = new Bot();
        bot.setId(7L);
        bot.setName("bot");
        GitIntegration integration = new GitIntegration();
        integration.setId(3L);
        integration.setProviderType(RepositoryType.GITEA);
        bot.setGitIntegration(integration);

        run = new PrWorkflowRun();
        run.setId(RUN_ID);
        run.setStatus(PrWorkflowRunStatus.WAITING_DEPLOY);
        when(runService.getById(RUN_ID)).thenReturn(run);

        target = new DeploymentTarget();
        target.setId(11L);
        target.setName("cve-scan");
        target.setStrategyType(DeploymentStrategyType.CI_ACTION_CVE_REPORT);
        target.setTimeoutSeconds(900);
        when(targetService.findByName("cve-scan")).thenReturn(Optional.of(target));

        when(client.getPullRequestDetails("acme", "web", 5L)).thenReturn(Optional.of(new PullRequestDetails(
                "title", "body", null, "feature/x", "head1234567", "main", "base1234567")));
        when(client.getPullRequestDiff("acme", "web", 5L)).thenReturn(DIFF_CODE);
        when(client.getDefaultBranch("acme", "web")).thenReturn("main");
        when(deploymentOrchestrator.requestDeployment(any(), any(), any()))
                .thenReturn(DeploymentResult.pending("{}"));
        when(notifier.awaitResult(eq(RUN_ID), anyLong())).thenReturn(null);
    }

    private CveImpactService.Request request(boolean commentWhenUnaffected) {
        return request(commentWhenUnaffected, FormalDecisionMode.NONE);
    }

    private CveImpactService.Request request(boolean commentWhenUnaffected, FormalDecisionMode decisionMode) {
        WebhookPayload payload = new WebhookPayload();
        WebhookPayload.Repository repository = new WebhookPayload.Repository();
        repository.setName("web");
        WebhookPayload.Owner owner = new WebhookPayload.Owner();
        owner.setLogin("acme");
        repository.setOwner(owner);
        payload.setRepository(repository);
        WebhookPayload.PullRequest pr = new WebhookPayload.PullRequest();
        pr.setNumber(5L);
        pr.setTitle("Bump lodash");
        payload.setPullRequest(pr);
        PrWorkflowContext context = new PrWorkflowContext(bot, payload, RUN_ID, (n, l) -> { }, () -> false);
        return new CveImpactService.Request(context, "cve-scan",
                GlobSet.of(Globs.splitList(CveImpactWorkflow.DEFAULT_SKIP_PATH_PATTERNS)),
                VulnerabilitySeverity.LOW, commentWhenUnaffected, 25, decisionMode, VulnerabilitySeverity.HIGH);
    }

    private static SecurityScan scan(long id, String sha) {
        SecurityScan scan = new SecurityScan();
        scan.setId(id);
        scan.setBranch("feature/x");
        scan.setCommitSha(sha);
        scan.setFindingCount(67);
        return scan;
    }

    private void storeOutput(long scanId, List<CveImpactRow> rows) {
        when(recorder.findings(anyLong())).thenReturn(List.of());
        when(recorder.record(any(), any(), any(), anyString()))
                .thenReturn(new CveImpactRecorder.StoredOutput(500L, "O77", NO_CANDIDATES));
        when(recorder.load(500L, scanId)).thenReturn(new CveImpactReport("O77", 5L, null,
                Map.of(VulnerabilitySeverity.HIGH, 67), rows, null));
    }

    private static CveImpactRow affectedRow() {
        return new CveImpactRow("O77-V1", ImpactClassification.AFFECTED_BY_CHANGE, ImpactDecider.AI,
                "CVE-2021-23337", List.of(), "Command injection", VulnerabilitySeverity.HIGH, null, "lodash",
                "package-lock.json", "4.17.20", List.of("4.17.21"), "new template call", List.of());
    }

    @Test
    void aDocsOnlyPullRequestDispatchesNothingAndPostsNoComment() {
        when(client.getPullRequestDiff("acme", "web", 5L)).thenReturn(DIFF_DOCS);

        CveImpactService.Result result = service.run(request(true));

        assertThat(result.status()).isEqualTo(CveImpactService.Result.Status.SKIPPED);
        verify(deploymentOrchestrator, never()).requestDeployment(any(), any(), any());
        verify(client, never()).postPullRequestComment(anyString(), anyString(), anyLong(), anyString());
    }

    @Test
    void theReportArrivesThenTheResultIsStoredAndPosted() throws Exception {
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty(), Optional.of(scan(1L, "head1234567")));
        storeOutput(1L, List.of(affectedRow()));

        CveImpactService.Result result = service.run(request(false));

        assertThat(result.status()).isEqualTo(CveImpactService.Result.Status.SUCCESS);
        assertThat(result.summary()).startsWith("O77: 67 finding(s)");
        ArgumentCaptor<DeploymentRevisions> revisions = ArgumentCaptor.forClass(DeploymentRevisions.class);
        verify(deploymentOrchestrator).requestDeployment(any(), eq(target), revisions.capture());
        assertThat(revisions.getValue()).isEqualTo(new DeploymentRevisions("feature/x", "head1234567", "main"));
        verify(runService).resumeFromDeploy(RUN_ID, null);
        ArgumentCaptor<String> comment = ArgumentCaptor.forClass(String.class);
        verify(client, times(1)).postPullRequestComment(eq("acme"), eq("web"), eq(5L), comment.capture());
        assertThat(comment.getValue()).contains("Affected by this change (1)", "O77-V1", "CVE-2021-23337",
                "Vulnerabilities in this commit: **67**");
        assertThat(comment.getValue()).doesNotContain("workflow-report");
    }

    @Test
    void theAssessmentRunsBetweenStoringAndRenderingWithThePullRequestsDiff() {
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty(), Optional.of(scan(1L, "head1234567")));
        storeOutput(1L, List.of(affectedRow()));

        service.run(request(false));

        var order = inOrder(recorder, assessment);
        order.verify(recorder).findings(1L);
        order.verify(recorder).record(any(), eq(1L), any(), argThat(reason -> reason.contains("at most 25")));
        order.verify(assessment).assess(argThat(r -> r.outputId() == 500L && DIFF_CODE.equals(r.diff())
                && "base1234567".equals(r.baseSha()) && "feature/x".equals(r.headRef())
                && r.selection() == NO_CANDIDATES));
        order.verify(recorder).load(500L, 1L);
    }

    @Test
    void aFailingAssessmentDoesNotFailTheRun() {
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty(), Optional.of(scan(1L, "head1234567")));
        storeOutput(1L, List.of(affectedRow()));
        when(assessment.assess(any())).thenThrow(new IllegalStateException("checkout broke"));

        CveImpactService.Result result = service.run(request(false));

        assertThat(result.status()).isEqualTo(CveImpactService.Result.Status.SUCCESS);
        verify(client, times(1)).postPullRequestComment(eq("acme"), eq("web"), eq(5L), anyString());
    }

    /**
     * The scanner's vulnerability database changes daily: a commit scanned by an earlier run is
     * scanned again, so the assessment works on the current list.
     */
    @Test
    void everyRunDispatchesANewScanAlsoForACommitScannedBefore() {
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty(), Optional.of(scan(1L, "head1234567")),
                Optional.empty(), Optional.of(scan(2L, "head1234567")));
        storeOutput(1L, List.of());
        when(recorder.load(500L, 2L)).thenReturn(new CveImpactReport("O78", 5L, null, Map.of(), List.of(), null));

        service.run(request(false));
        service.run(request(false));

        verify(deploymentOrchestrator, times(2)).requestDeployment(any(), eq(target), any());
        verify(recorder).load(500L, 1L);
        verify(recorder).load(500L, 2L);
        // No verdict needs attention and commentWhenUnaffected is off: no comment.
        verify(client, never()).postPullRequestComment(anyString(), anyString(), anyLong(), anyString());
    }

    @Test
    void commentWhenUnaffectedPostsTheAbsoluteFigures() {
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty(), Optional.of(scan(1L, "head1234567")));
        storeOutput(1L, List.of());

        service.run(request(true));

        ArgumentCaptor<String> comment = ArgumentCaptor.forClass(String.class);
        verify(client).postPullRequestComment(eq("acme"), eq("web"), eq(5L), comment.capture());
        assertThat(comment.getValue()).contains("Vulnerabilities in this commit: **67** findings (high 67)");
    }

    @Test
    void aCiFailureEndsTheRunWithOneComment() throws Exception {
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty());
        when(notifier.awaitResult(eq(RUN_ID), anyLong())).thenReturn(
                new DeploymentCallbackNotifier.CallbackResult(DeploymentStatus.FAILED, null, "trivy exited 1"));

        CveImpactService.Result result = service.run(request(false));

        assertThat(result.status()).isEqualTo(CveImpactService.Result.Status.FAILED);
        ArgumentCaptor<String> comment = ArgumentCaptor.forClass(String.class);
        verify(client, times(1)).postPullRequestComment(eq("acme"), eq("web"), eq(5L), comment.capture());
        assertThat(comment.getValue()).contains("trivy exited 1");
        verify(recorder, never()).record(any(), any(), any(), anyString());
    }

    @Test
    void aFailureReportedThroughTheStatusCallbackEndsTheRun() {
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty());
        run.setStatus(PrWorkflowRunStatus.FAILED);
        run.setSummary("Deployment callback reported FAILED: scan failed");

        CveImpactService.Result result = service.run(request(false));

        assertThat(result.status()).isEqualTo(CveImpactService.Result.Status.FAILED);
        assertThat(result.summary()).contains("scan failed");
    }

    @Test
    void aTimeoutEndsTheRunWithTheTimeoutInTheComment() {
        target.setTimeoutSeconds(1);
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty());

        CveImpactService.Result result = service.run(request(false));

        assertThat(result.status()).isEqualTo(CveImpactService.Result.Status.FAILED);
        ArgumentCaptor<String> comment = ArgumentCaptor.forClass(String.class);
        verify(client).postPullRequestComment(eq("acme"), eq("web"), eq(5L), comment.capture());
        assertThat(comment.getValue()).contains("timed out after 1s");
    }

    @Test
    void aCiRunThatFinishesWithoutTheReportFails() throws Exception {
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty());
        when(notifier.awaitResult(eq(RUN_ID), anyLong())).thenReturn(
                new DeploymentCallbackNotifier.CallbackResult(DeploymentStatus.READY, null, null));

        CveImpactService.Result result = service.run(request(false));

        assertThat(result.status()).isEqualTo(CveImpactService.Result.Status.FAILED);
        assertThat(result.summary()).contains("without uploading a report");
    }

    @Test
    void aSupersededRunStopsWaiting() {
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty());
        run.setStatus(PrWorkflowRunStatus.CANCELLED);

        assertThatThrownBy(() -> service.run(request(false))).isInstanceOf(WorkflowCancelledException.class);
    }

    @Test
    void aMissingOrMistypedTargetSkipsWithAComment() {
        when(targetService.findByName("cve-scan")).thenReturn(Optional.empty());

        CveImpactService.Result result = service.run(request(false));

        assertThat(result.status()).isEqualTo(CveImpactService.Result.Status.SKIPPED);
        verify(client, times(1)).postPullRequestComment(eq("acme"), eq("web"), eq(5L), anyString());
        verify(deploymentOrchestrator, never()).requestDeployment(any(), any(), any());
    }

    @Test
    void aProviderWithoutDispatchSkipsWithACommentNeverFails() {
        bot.getGitIntegration().setProviderType(RepositoryType.AZURE_DEVOPS);

        CveImpactService.Result result = service.run(request(false));

        assertThat(result.status()).isEqualTo(CveImpactService.Result.Status.SKIPPED);
        verify(client, times(1)).postPullRequestComment(eq("acme"), eq("web"), eq(5L), anyString());
        verify(deploymentOrchestrator, never()).requestDeployment(any(), any(), any());
    }

    @Test
    void anAffectedHighFindingIsPostedAsAChangeRequestAndRecorded() {
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty(), Optional.of(scan(1L, "head1234567")));
        storeOutput(1L, List.of(affectedRow()));

        CveImpactService.Result result = service.run(request(false, FormalDecisionMode.REQUEST_CHANGES_ON_AFFECTED));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(client).postReview(eq("acme"), eq("web"), eq(5L), body.capture(), eq(PostReviewAction.REQUEST_CHANGES));
        assertThat(body.getValue()).contains("Affected by this change (1)", "**Changes requested:** 1 finding at "
                + "or above *high* is affected by this change (`O77-V1`)");
        verify(client, never()).postPullRequestComment(anyString(), anyString(), anyLong(), anyString());
        verify(recorder).recordDecision(1L, PostReviewAction.REQUEST_CHANGES);
        assertThat(result.summary()).endsWith("formal decision REQUEST_CHANGES");
    }

    @Test
    void aCleanCommitApprovesOnlyWhenTheWorkflowsOwnRequestIsPending() {
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty(), Optional.of(scan(1L, "head1234567")));
        storeOutput(1L, List.of());
        when(recorder.changeRequestPending(any(), eq(1L))).thenReturn(true);

        service.run(request(false, FormalDecisionMode.REQUEST_CHANGES_ON_AFFECTED));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(client).postReview(eq("acme"), eq("web"), eq(5L), body.capture(), eq(PostReviewAction.APPROVE));
        assertThat(body.getValue()).contains("**Change request lifted:**", "not a review of the pull request");
        verify(recorder).recordDecision(1L, PostReviewAction.APPROVE);
    }

    @Test
    void withoutAPendingRequestACleanCommitPostsNothingAndNeverApproves() {
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty(), Optional.of(scan(1L, "head1234567")));
        storeOutput(1L, List.of());
        when(recorder.changeRequestPending(any(), eq(1L))).thenReturn(false);

        service.run(request(false, FormalDecisionMode.REQUEST_CHANGES_ON_AFFECTED));

        verify(client, never()).postReview(anyString(), anyString(), anyLong(), anyString(), any());
        verify(client, never()).postPullRequestComment(anyString(), anyString(), anyLong(), anyString());
        verify(recorder, never()).recordDecision(anyLong(), any());
    }

    @Test
    void aRefusedReviewFallsBackToACommentAndRecordsNoDecision() {
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty(), Optional.of(scan(1L, "head1234567")));
        storeOutput(1L, List.of(affectedRow()));
        Mockito.doThrow(new IllegalStateException("403 reviews disabled")).when(client)
                .postReview(anyString(), anyString(), anyLong(), anyString(), any());

        CveImpactService.Result result = service.run(request(false, FormalDecisionMode.REQUEST_CHANGES_ON_AFFECTED));

        assertThat(result.status()).isEqualTo(CveImpactService.Result.Status.SUCCESS);
        verify(client).postPullRequestComment(eq("acme"), eq("web"), eq(5L), anyString());
        verify(recorder, never()).recordDecision(anyLong(), any());
        assertThat(result.summary()).doesNotContain("formal decision");
    }

    @Test
    void theModeNoneKeepsThePlainCommentAndNeverReadsTheHistory() {
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty(), Optional.of(scan(1L, "head1234567")));
        storeOutput(1L, List.of(affectedRow()));

        service.run(request(false));

        verify(client, never()).postReview(anyString(), anyString(), anyLong(), anyString(), any());
        verify(client).postPullRequestComment(eq("acme"), eq("web"), eq(5L), anyString());
        verify(recorder, never()).changeRequestPending(any(), anyLong());
    }

    @Test
    void postsItsCommentsInTheBotsLanguageAndKeepsTheRunSummaryEnglish() {
        bot.setLanguage("pl");
        target.setTimeoutSeconds(1);
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty());

        CveImpactService.Result result = service.run(request(false));

        assertThat(result.summary()).isEqualTo("timed out after 1s waiting for the scan report.");
        ArgumentCaptor<String> comment = ArgumentCaptor.forClass(String.class);
        verify(client).postPullRequestComment(eq("acme"), eq("web"), eq(5L), comment.capture());
        assertThat(comment.getValue())
                .contains(BotLanguages.text("pl", "prWorkflow.cveImpact.failed", "**PR #5**",
                        BotLanguages.text("pl", "prWorkflow.cveImpact.timedOut", "1")))
                .doesNotContain("timed out", "could not be completed");
    }

    @Test
    void postsTheReportAndTheDecisionInTheBotsLanguage() {
        bot.setLanguage("pl");
        when(recorder.scanOfRun(RUN_ID)).thenReturn(Optional.empty(), Optional.of(scan(1L, "head1234567")));
        storeOutput(1L, List.of(affectedRow()));

        service.run(request(false, FormalDecisionMode.REQUEST_CHANGES_ON_AFFECTED));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(client).postReview(eq("acme"), eq("web"), eq(5L), body.capture(), eq(PostReviewAction.REQUEST_CHANGES));
        assertThat(body.getValue())
                .contains(BotLanguages.text("pl", "prWorkflow.cveImpact.sectionAffected") + " (1)")
                .contains("**" + BotLanguages.text("pl", "prWorkflow.cveImpact.changesRequested") + ":**")
                .doesNotContain("Affected by this change", "Changes requested");
    }
}
