package org.remus.giteabot.prworkflow.cveimpact;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.prworkflow.PrPayloadHydrator;
import org.remus.giteabot.prworkflow.PrWorkflowRunService;
import org.remus.giteabot.prworkflow.WorkflowCancelledException;
import org.remus.giteabot.prworkflow.config.DeploymentTargetService;
import org.remus.giteabot.prworkflow.config.entity.DeploymentTarget;
import org.remus.giteabot.prworkflow.cveimpact.model.CandidateSelection;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactReport;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactRow;
import org.remus.giteabot.prworkflow.cveimpact.model.FormalDecision;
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
import org.remus.giteabot.security.model.VulnerabilitySeverity;
import org.remus.giteabot.util.GlobSet;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Core flow of the {@code cve-impact} workflow. Not a Spring singleton — created per bot by
 * {@link CveImpactServiceFactory} with the bot's Git client.
 *
 * <ol>
 *     <li>Pin the PR's head commit and branch; skip without a comment when every changed file
 *     matches the skip patterns; skip with a comment for a missing target, an unsupported provider
 *     or a fork PR the provider cannot dispatch for.</li>
 *     <li>Dispatch the {@code CI_ACTION_CVE_REPORT} target on every run — also for a commit scanned
 *     before, because the scanner's vulnerability database changes — and wait for the report,
 *     re-checking the stored scan in short slices, so neither a lost wake-up nor a second instance
 *     can strand the run.</li>
 *     <li>Select the candidates: findings whose ecosystem's source or manifest files the PR changes
 *     ({@link CveImpactCandidateSelector}); store them ({@link CveImpactRecorder}).</li>
 *     <li>Let {@link CveImpactAssessment} judge with the AI whether the change affects or mitigates
 *     them (verified evidence).</li>
 *     <li>Render the comment from the stored rows: the head commit's absolute figures and the
 *     verdicts.</li>
 * </ol>
 *
 * <p>The run does not hold the AI concurrency slot while it waits for CI (see
 * {@link CveImpactWorkflow}); the assessment takes it only for the agent call.</p>
 *
 * <p>The comments are posted in the bot's response language; the run summary stays English.</p>
 */
@Slf4j
public class CveImpactService {

    static final long DEFAULT_WAIT_SLICE_MILLIS = 5_000L;

    private static final Pattern DIFF_HEADER = Pattern.compile("^diff --git a/(.+?) b/(.+?)$", Pattern.MULTILINE);

    private final RepositoryApiClient client;
    private final DeploymentOrchestrator deploymentOrchestrator;
    private final DeploymentTargetService deploymentTargetService;
    private final DeploymentCallbackNotifier callbackNotifier;
    private final PrWorkflowRunService runService;
    private final WorkspaceService workspaceService;
    private final CveImpactRecorder recorder;
    private final CveImpactAssessment assessment;
    private long waitSliceMillis = DEFAULT_WAIT_SLICE_MILLIS;

    public CveImpactService(RepositoryApiClient client,
                            DeploymentOrchestrator deploymentOrchestrator,
                            DeploymentTargetService deploymentTargetService,
                            DeploymentCallbackNotifier callbackNotifier,
                            PrWorkflowRunService runService,
                            WorkspaceService workspaceService,
                            CveImpactRecorder recorder,
                            CveImpactAssessment assessment) {
        this.client = client;
        this.deploymentOrchestrator = deploymentOrchestrator;
        this.deploymentTargetService = deploymentTargetService;
        this.callbackNotifier = callbackNotifier;
        this.runService = runService;
        this.workspaceService = workspaceService;
        this.recorder = recorder;
        this.assessment = assessment;
    }

    /** Test seam: how long one wait slice lasts before the stored scan is re-checked. */
    void setWaitSliceMillis(long waitSliceMillis) {
        this.waitSliceMillis = Math.max(1L, waitSliceMillis);
    }

    /**
     * Inputs resolved from the workflow params by {@link CveImpactWorkflow}.
     *
     * @param maxAiFindings       cap on the candidates the AI assesses per run
     * @param decisionMode        whether the result is also a review decision (R4)
     * @param decisionMinSeverity lowest severity of an affected finding that requests changes
     */
    public record Request(PrWorkflowContext context,
                          String targetName,
                          GlobSet skipGlobs,
                          VulnerabilitySeverity minSeverity,
                          boolean commentWhenUnaffected,
                          int maxAiFindings,
                          FormalDecisionMode decisionMode,
                          VulnerabilitySeverity decisionMinSeverity) {
    }

    /** Terminal result the workflow maps onto a {@code WorkflowResult}. */
    public record Result(Status status, String summary) {
        public enum Status { SUCCESS, FAILED, SKIPPED }

        public static Result success(String s) { return new Result(Status.SUCCESS, s); }
        public static Result failed(String s) { return new Result(Status.FAILED, s); }
        public static Result skipped(String s) { return new Result(Status.SKIPPED, s); }
    }

    public Result run(Request request) {
        PrWorkflowContext context = request.context();
        Bot bot = context.bot();
        WebhookPayload payload = context.payload();
        String owner = payload.getRepository().getOwner().getLogin();
        String repo = payload.getRepository().getName();
        long prNumber = PrPayloadHydrator.resolvePrNumberOrZero(payload);
        String language = bot == null ? null : bot.getLanguage();

        // ---- 1. Pin the head commit. The base commit is only read for evidence on removed lines.
        PullRequestDetails details = details(owner, repo, prNumber);
        WebhookPayload.PullRequest pr = payload.getPullRequest();
        String headSha = firstNonBlank(details == null ? null : details.headSha(),
                pr == null || pr.getHead() == null ? null : pr.getHead().getSha());
        String headRef = firstNonBlank(details == null ? null : details.headRef(),
                pr == null || pr.getHead() == null ? null : pr.getHead().getRef());
        String baseSha = firstNonBlank(details == null ? null : details.baseSha(),
                pr == null || pr.getBase() == null ? null : pr.getBase().getSha());
        if (headSha == null) {
            postComment(owner, repo, prNumber, CveImpactSummaryRenderer.renderSkipped(prNumber,
                    BotLanguages.text(language, "prWorkflow.cveImpact.noHeadCommit"), language));
            return Result.skipped("Head commit unknown");
        }

        String diff = diff(owner, repo, prNumber);
        List<String> changed = changedFiles(diff);
        if (!changed.isEmpty() && !request.skipGlobs().isEmpty()
                && changed.stream().allMatch(request.skipGlobs()::matches)) {
            context.appendStep("cve-impact-skip", "All " + changed.size()
                    + " changed file(s) match the skip patterns; no scan dispatched");
            return Result.skipped("Only files matching the skip patterns changed");
        }

        // ---- 2. Target and provider checks.
        DeploymentTarget target = deploymentTargetService.findByName(request.targetName()).orElse(null);
        if (target == null || target.getStrategyType() != DeploymentStrategyType.CI_ACTION_CVE_REPORT) {
            postComment(owner, repo, prNumber, CveImpactSummaryRenderer.renderSkipped(prNumber,
                    target == null
                            ? BotLanguages.text(language, "prWorkflow.cveImpact.noTarget")
                            : BotLanguages.text(language, "prWorkflow.cveImpact.wrongTargetType",
                                    "`CI_ACTION_CVE_REPORT`"), language));
            return Result.skipped("CVE report target missing or of the wrong type");
        }
        RepositoryType provider = bot.getGitIntegration() == null ? null : bot.getGitIntegration().getProviderType();
        Long gitIntegrationId = bot.getGitIntegration() == null ? null : bot.getGitIntegration().getId();
        if (provider == RepositoryType.AZURE_DEVOPS) {
            postComment(owner, repo, prNumber, CveImpactSummaryRenderer.renderSkipped(prNumber,
                    BotLanguages.text(language, "prWorkflow.cveImpact.azureDevOps"), language));
            return Result.skipped("Provider cannot dispatch CI jobs");
        }
        if (provider != RepositoryType.GITHUB && isFork(owner, repo, headRef, prNumber)) {
            postComment(owner, repo, prNumber, CveImpactSummaryRenderer.renderSkipped(prNumber,
                    BotLanguages.text(language, "prWorkflow.cveImpact.fork"), language));
            return Result.skipped("Fork pull request");
        }

        // ---- 3. Dispatch and wait. Always a new scan: the scanner's vulnerability database changes
        // daily, so an earlier scan of the same commit can miss vulnerabilities published since.
        String defaultBranch = defaultBranch(owner, repo);
        context.requireActive("before dispatching the CVE scan");
        DeploymentResult dispatched;
        try {
            dispatched = deploymentOrchestrator.requestDeployment(context, target,
                    new DeploymentRevisions(headRef, headSha, defaultBranch));
        } catch (WorkflowCancelledException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("cve-impact: dispatch failed for PR #{} in {}/{}: {}", prNumber, owner, repo, e.getMessage());
            return fail(owner, repo, prNumber, LocalizedText.of("prWorkflow.cveImpact.dispatchFailed",
                    String.valueOf(e.getMessage())), language);
        }
        if (dispatched.status() == DeploymentStatus.REJECTED || dispatched.status() == DeploymentStatus.FAILED) {
            return fail(owner, repo, prNumber, LocalizedText.of("prWorkflow.cveImpact.dispatchFailed",
                    String.valueOf(dispatched.errorMessage() == null ? dispatched.status() : dispatched.errorMessage())),
                    language);
        }
        context.appendStep("cve-impact-dispatch", "Dispatched the CVE scan job for " + headRef + " @ "
                + shortSha(headSha) + "; waiting up to " + target.getTimeoutSeconds() + "s");

        WaitOutcome waited = awaitReport(context.runId(), target.getTimeoutSeconds());
        if (waited.failure() != null) {
            return fail(owner, repo, prNumber, waited.failure(), language);
        }
        runService.resumeFromDeploy(context.runId(), null);
        SecurityScan scan = waited.scan();

        // ---- 4. Select and store the candidates.
        int maxAiFindings = request.maxAiFindings();
        CandidateSelection selection = CveImpactCandidateSelector.select(recorder.findings(scan.getId()), diff,
                maxAiFindings);
        CveImpactRecorder.OutputScope scope = new CveImpactRecorder.OutputScope(
                gitIntegrationId, bot.getId(), owner, repo, null, prNumber, context.runId(),
                pr == null || pr.getUser() == null ? null : pr.getUser().getLogin(),
                pr == null ? null : pr.getTitle());
        CveImpactRecorder.StoredOutput output = recorder.record(scope,
                scan.getId(), selection, "Not analysed (limit): at most " + maxAiFindings
                        + " findings are assessed by the AI per run.");
        context.appendStep("cve-impact-scan", scan.getFindingCount() + " finding(s) in " + shortSha(headSha) + "; "
                + selection.selected().size() + " candidate(s) for the AI, " + selection.overLimit().size()
                + " over the limit");

        // ---- 5. AI assessment, then render from the stored rows.
        assess(request, owner, repo, prNumber, headRef, baseSha, pr == null ? null : pr.getTitle(), diff,
                output);
        CveImpactReport report = recorder.load(output.id(), scan.getId());
        FormalDecision decision = decide(request, scope, scan.getId(), report);
        String body = CveImpactSummaryRenderer.renderReport(report, request.minSeverity(), language);
        String posted = null;
        if (decision.action() != PostReviewAction.NONE) {
            posted = publishDecision(context, owner, repo, prNumber, scan.getId(),
                    body + "\n" + CveImpactSummaryRenderer.renderDecision(decision, language), decision);
        } else if (CveImpactSummaryRenderer.needsAttention(report) || request.commentWhenUnaffected()) {
            postComment(owner, repo, prNumber, body);
        }
        return Result.success(output.reference() + ": " + summarize(report)
                + (posted == null ? "" : ", formal decision " + posted));
    }

    /** Step 6 (R4): the review action from the stored verdicts; NONE unless the mode asks for one. */
    private FormalDecision decide(Request request, CveImpactRecorder.OutputScope scope, Long scanId,
                                  CveImpactReport report) {
        if (request.decisionMode() != FormalDecisionMode.REQUEST_CHANGES_ON_AFFECTED) {
            return FormalDecision.none(request.decisionMinSeverity());
        }
        boolean pending;
        try {
            pending = recorder.changeRequestPending(scope, scanId);
        } catch (RuntimeException e) {
            // Without the history the workflow cannot know whether it has a request to lift: no approval.
            log.warn("cve-impact: could not read the earlier decisions of PR #{}: {}", scope.prNumber(),
                    e.getMessage());
            pending = false;
        }
        return CveImpactDecision.decide(report, request.decisionMode(), request.decisionMinSeverity(), pending);
    }

    /**
     * Submits the comment as a review with the decided action and records it for the next run. A
     * refused review falls back to a plain comment and records nothing, so no request is pending.
     *
     * @return the action posted, or {@code null} when it fell back to a comment
     */
    private String publishDecision(PrWorkflowContext context, String owner, String repo, long prNumber, Long scanId,
                                   String body, FormalDecision decision) {
        try {
            client.postReview(owner, repo, prNumber, body, decision.action());
        } catch (RuntimeException e) {
            log.warn("cve-impact: posting the {} review on PR #{} failed ({}); posting a plain comment instead",
                    decision.action(), prNumber, e.getMessage());
            postComment(owner, repo, prNumber, body);
            context.appendStep("cve-impact-decision", decision.action() + " was refused by the provider; "
                    + "posted as a comment");
            return null;
        }
        try {
            recorder.recordDecision(scanId, decision.action());
        } catch (RuntimeException e) {
            log.warn("cve-impact: could not record the {} decision for PR #{}: {}", decision.action(), prNumber,
                    e.getMessage());
        }
        context.appendStep("cve-impact-decision", decision.action() + (decision.blocking().isEmpty() ? ""
                : " for " + String.join(", ", decision.blocking())));
        return decision.action().name();
    }

    /**
     * Step 5: the AI assessment, on every run. Never fails the run — candidates it cannot assess stay
     * {@code NEEDS_HUMAN}.
     */
    private void assess(Request request, String owner, String repo, long prNumber, String headRef, String baseSha,
                        String prTitle, String diff, CveImpactRecorder.StoredOutput output) {
        if (assessment == null) {
            return;
        }
        PrWorkflowContext context = request.context();
        try {
            CveImpactAssessment.Outcome outcome = assessment.assess(new CveImpactAssessment.Request(
                    context, owner, repo, prNumber, headRef, baseSha, prTitle, diff, output.id(),
                    output.selection()));
            context.appendStep("cve-impact-assessment", outcome.describe());
        } catch (WorkflowCancelledException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("cve-impact: assessment failed for PR #{} in {}/{}: {}", prNumber, owner, repo,
                    e.getMessage(), e);
            context.appendStep("cve-impact-assessment", "Skipped after an error: " + e.getMessage());
        }
    }

    /** What the wait for the report ended with; {@code failure} is posted in the bot's language. */
    record WaitOutcome(SecurityScan scan, LocalizedText failure) {
    }

    /**
     * Waits until the run's report is stored, the CI job fails, the run is superseded, or
     * {@code timeoutSeconds} pass. Wakes on the {@link DeploymentCallbackNotifier} (upload endpoint,
     * status callback, {@code CiActionPoller}) and re-checks the stored state at least every slice.
     */
    WaitOutcome awaitReport(Long runId, int timeoutSeconds) {
        long deadline = System.nanoTime() + Math.max(1, timeoutSeconds) * 1_000_000_000L;
        boolean ciFinished = false;
        while (true) {
            PrWorkflowRun run = runService.getById(runId);
            if (run.getStatus() == PrWorkflowRunStatus.CANCELLED) {
                throw new WorkflowCancelledException("Run " + runId + " was superseded while waiting for the CVE scan");
            }
            if (run.getStatus() == PrWorkflowRunStatus.FAILED) {
                return new WaitOutcome(null, run.getSummary() == null
                        ? LocalizedText.of("prWorkflow.cveImpact.ciReportedFailure")
                        : LocalizedText.of("prWorkflow.cveImpact.ciReportedFailureWith", run.getSummary()));
            }
            Optional<SecurityScan> scan = recorder.scanOfRun(runId);
            if (scan.isPresent()) {
                return new WaitOutcome(scan.get(), null);
            }
            if (ciFinished) {
                return new WaitOutcome(null, LocalizedText.of("prWorkflow.cveImpact.noReport"));
            }
            long remainingMillis = (deadline - System.nanoTime()) / 1_000_000L;
            if (remainingMillis <= 0) {
                return new WaitOutcome(null, LocalizedText.of("prWorkflow.cveImpact.timedOut",
                        String.valueOf(timeoutSeconds)));
            }
            DeploymentCallbackNotifier.CallbackResult callback;
            try {
                callback = callbackNotifier.awaitResult(runId, Math.min(remainingMillis, waitSliceMillis));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new WorkflowCancelledException("Interrupted while waiting for the CVE scan of run " + runId);
            }
            if (callback == null) {
                continue;
            }
            if (callback.status() == DeploymentStatus.FAILED || callback.status() == DeploymentStatus.REJECTED) {
                return new WaitOutcome(null, callback.errorMessage() == null
                        ? LocalizedText.of("prWorkflow.cveImpact.ciFailed")
                        : LocalizedText.of("prWorkflow.cveImpact.ciFailedWith", callback.errorMessage()));
            }
            if (callback.status() == DeploymentStatus.READY) {
                // Either the upload is in (the next check sees it), or the CI run finished
                // (CiActionPoller) — then one more check decides whether the report is missing.
                ciFinished = true;
            }
        }
    }

    /** Posts the failure in the bot's language; the run summary keeps the English text. */
    private Result fail(String owner, String repo, long prNumber, LocalizedText reason, String language) {
        postComment(owner, repo, prNumber, CveImpactSummaryRenderer.renderFailed(prNumber, reason.in(language), language));
        return Result.failed(reason.english());
    }

    private PullRequestDetails details(String owner, String repo, long prNumber) {
        try {
            return client.getPullRequestDetails(owner, repo, prNumber).orElse(null);
        } catch (RuntimeException e) {
            log.debug("cve-impact: PR details lookup failed for #{}: {}", prNumber, e.getMessage());
            return null;
        }
    }

    private String defaultBranch(String owner, String repo) {
        try {
            return client.getDefaultBranch(owner, repo);
        } catch (RuntimeException e) {
            log.debug("cve-impact: default branch lookup failed for {}/{}: {}", owner, repo, e.getMessage());
            return null;
        }
    }

    private boolean isFork(String owner, String repo, String headRef, long prNumber) {
        try {
            return workspaceService.isAuthoritativePullRequestFromFork(client, owner, repo, headRef, prNumber);
        } catch (RuntimeException e) {
            log.debug("cve-impact: fork check failed for PR #{}: {}", prNumber, e.getMessage());
            return false;
        }
    }

    /** The PR's unified diff; {@code null} when unavailable. */
    private String diff(String owner, String repo, long prNumber) {
        try {
            return client.getPullRequestDiff(owner, repo, prNumber);
        } catch (RuntimeException e) {
            log.debug("cve-impact: diff lookup failed for PR #{}: {}", prNumber, e.getMessage());
            return null;
        }
    }

    /** Paths the PR changes, from its unified diff; empty when the diff is unavailable. */
    static List<String> changedFiles(String diff) {
        if (diff == null || diff.isBlank()) {
            return List.of();
        }
        Set<String> paths = new LinkedHashSet<>();
        Matcher matcher = DIFF_HEADER.matcher(diff);
        while (matcher.find()) {
            String bPath = matcher.group(2);
            paths.add("/dev/null".equals(bPath) ? matcher.group(1) : bPath);
        }
        return new ArrayList<>(paths);
    }

    private void postComment(String owner, String repo, long prNumber, String body) {
        try {
            client.postPullRequestComment(owner, repo, prNumber, body);
        } catch (RuntimeException e) {
            log.warn("Failed to post cve-impact comment on PR #{}: {}", prNumber, e.getMessage());
        }
    }

    private static String summarize(CveImpactReport report) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (CveImpactRow row : report.rows()) {
            counts.merge(row.classification().name().toLowerCase(Locale.ROOT), 1, Integer::sum);
        }
        return report.totalFindings() + " finding(s)" + (counts.isEmpty() ? "" : ", verdicts " + counts);
    }

    private static String shortSha(String sha) {
        return sha == null ? "?" : sha.length() > 7 ? sha.substring(0, 7) : sha;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : (b != null && !b.isBlank() ? b : null);
    }
}
