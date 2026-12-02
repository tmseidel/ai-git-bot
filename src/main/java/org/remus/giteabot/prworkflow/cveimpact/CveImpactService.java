package org.remus.giteabot.prworkflow.cveimpact;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.prworkflow.PrPayloadHydrator;
import org.remus.giteabot.prworkflow.PrWorkflowRunService;
import org.remus.giteabot.prworkflow.WorkflowCancelledException;
import org.remus.giteabot.prworkflow.config.DeploymentTargetService;
import org.remus.giteabot.prworkflow.config.entity.DeploymentTarget;
import org.remus.giteabot.prworkflow.cveimpact.model.CveImpactReport;
import org.remus.giteabot.prworkflow.cveimpact.model.ImpactDraft;
import org.remus.giteabot.prworkflow.cveimpact.model.OccurrenceView;
import org.remus.giteabot.prworkflow.cveimpact.model.PackagePresence;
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
import org.remus.giteabot.repository.model.PullRequestDetails;
import org.remus.giteabot.repository.model.RepositoryType;
import org.remus.giteabot.security.entity.SecurityScan;
import org.remus.giteabot.security.model.ScanRole;
import org.remus.giteabot.security.model.VulnerabilitySeverity;
import org.remus.giteabot.security.report.ReportText;
import org.remus.giteabot.util.GlobSet;
import org.springframework.web.client.HttpClientErrorException;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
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
 * Core flow of the {@code cve-impact} workflow (release 1: comparison without AI). Not a Spring
 * singleton — created per bot by {@link CveImpactServiceFactory} with the bot's Git client.
 *
 * <ol>
 *     <li>Pin the PR's base and head commits; skip without a comment when every changed file
 *     matches the skip patterns; skip with a comment for a missing target, an unsupported provider
 *     or a fork PR the provider cannot dispatch for.</li>
 *     <li>Reuse stored scans of exactly these two commits, or dispatch the
 *     {@code CI_ACTION_CVE_REPORT} target and wait for both uploads — re-checking the stored scans
 *     in short slices, so neither a lost wake-up nor a second instance can strand the run.</li>
 *     <li>Compare base and head ({@link CveImpactComparator}), store the result
 *     ({@link CveImpactRecorder}) and render the comment from the stored rows.</li>
 * </ol>
 *
 * <p>The run never holds the AI concurrency slot (see {@link CveImpactWorkflow}): release 1 makes
 * no AI request at all.</p>
 */
@Slf4j
public class CveImpactService {

    static final long DEFAULT_WAIT_SLICE_MILLIS = 5_000L;
    static final int MAX_MANIFEST_LOOKUPS = 50;

    private static final Pattern DIFF_HEADER = Pattern.compile("^diff --git a/(.+?) b/(.+?)$", Pattern.MULTILINE);

    private final RepositoryApiClient client;
    private final DeploymentOrchestrator deploymentOrchestrator;
    private final DeploymentTargetService deploymentTargetService;
    private final DeploymentCallbackNotifier callbackNotifier;
    private final PrWorkflowRunService runService;
    private final WorkspaceService workspaceService;
    private final CveImpactRecorder recorder;
    private long waitSliceMillis = DEFAULT_WAIT_SLICE_MILLIS;

    public CveImpactService(RepositoryApiClient client,
                            DeploymentOrchestrator deploymentOrchestrator,
                            DeploymentTargetService deploymentTargetService,
                            DeploymentCallbackNotifier callbackNotifier,
                            PrWorkflowRunService runService,
                            WorkspaceService workspaceService,
                            CveImpactRecorder recorder) {
        this.client = client;
        this.deploymentOrchestrator = deploymentOrchestrator;
        this.deploymentTargetService = deploymentTargetService;
        this.callbackNotifier = callbackNotifier;
        this.runService = runService;
        this.workspaceService = workspaceService;
        this.recorder = recorder;
    }

    /** Test seam: how long one wait slice lasts before the stored scans are re-checked. */
    void setWaitSliceMillis(long waitSliceMillis) {
        this.waitSliceMillis = Math.max(1L, waitSliceMillis);
    }

    /** Inputs resolved from the workflow params by {@link CveImpactWorkflow}. */
    public record Request(PrWorkflowContext context,
                          String targetName,
                          GlobSet skipGlobs,
                          VulnerabilitySeverity minSeverity,
                          boolean commentWhenUnaffected) {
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

        // ---- 1. Pin the commits.
        PullRequestDetails details = details(owner, repo, prNumber);
        WebhookPayload.PullRequest pr = payload.getPullRequest();
        String headSha = firstNonBlank(details == null ? null : details.headSha(),
                pr == null || pr.getHead() == null ? null : pr.getHead().getSha());
        String headRef = firstNonBlank(details == null ? null : details.headRef(),
                pr == null || pr.getHead() == null ? null : pr.getHead().getRef());
        String baseSha = firstNonBlank(details == null ? null : details.baseSha(),
                pr == null || pr.getBase() == null ? null : pr.getBase().getSha());
        String baseRef = firstNonBlank(details == null ? null : details.baseRef(),
                pr == null || pr.getBase() == null ? null : pr.getBase().getRef());
        if (headSha == null || baseSha == null) {
            postComment(owner, repo, prNumber, CveImpactSummaryRenderer.renderSkipped(prNumber,
                    "the pull request's base and head commits could not be determined."));
            return Result.skipped("Base or head commit unknown");
        }

        List<String> changed = changedFiles(owner, repo, prNumber);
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
                            ? "the configured CVE report target does not exist."
                            : "the configured target is not of type `CI_ACTION_CVE_REPORT`."));
            return Result.skipped("CVE report target missing or of the wrong type");
        }
        RepositoryType provider = bot.getGitIntegration() == null ? null : bot.getGitIntegration().getProviderType();

        Long gitIntegrationId = bot.getGitIntegration() == null ? null : bot.getGitIntegration().getId();
        Optional<SecurityScan> reusedBase = recorder.latestScanOf(gitIntegrationId, owner, repo, ScanRole.BASE, baseSha);
        Optional<SecurityScan> reusedHead = recorder.latestScanOf(gitIntegrationId, owner, repo, ScanRole.HEAD, headSha);
        SecurityScan baseScan;
        SecurityScan headScan;
        if (reusedBase.isPresent() && reusedHead.isPresent()) {
            baseScan = reusedBase.get();
            headScan = reusedHead.get();
            context.appendStep("cve-impact-reuse", "Reusing stored scans of base " + shortSha(baseSha)
                    + " and head " + shortSha(headSha) + "; no CI job dispatched");
        } else {
            if (provider == RepositoryType.AZURE_DEVOPS) {
                postComment(owner, repo, prNumber, CveImpactSummaryRenderer.renderSkipped(prNumber,
                        "Azure DevOps cannot dispatch a CI job for the scan."));
                return Result.skipped("Provider cannot dispatch CI jobs");
            }
            if (provider != RepositoryType.GITHUB && isFork(owner, repo, headRef, prNumber)) {
                postComment(owner, repo, prNumber, CveImpactSummaryRenderer.renderSkipped(prNumber,
                        "this provider cannot run the scan job for a pull request from a fork."));
                return Result.skipped("Fork pull request");
            }

            // ---- 3. Dispatch and wait.
            String defaultBranch = defaultBranch(owner, repo);
            context.requireActive("before dispatching the CVE scan");
            DeploymentResult dispatched;
            try {
                dispatched = deploymentOrchestrator.requestDeployment(context, target,
                        new DeploymentRevisions(headRef, headSha, baseRef, baseSha, defaultBranch));
            } catch (WorkflowCancelledException e) {
                throw e;
            } catch (RuntimeException e) {
                log.warn("cve-impact: dispatch failed for PR #{} in {}/{}: {}", prNumber, owner, repo, e.getMessage());
                return fail(owner, repo, prNumber, "the CI scan job could not be dispatched: " + e.getMessage());
            }
            if (dispatched.status() == DeploymentStatus.REJECTED || dispatched.status() == DeploymentStatus.FAILED) {
                return fail(owner, repo, prNumber, "the CI scan job could not be dispatched: "
                        + (dispatched.errorMessage() == null ? dispatched.status() : dispatched.errorMessage()));
            }
            context.appendStep("cve-impact-dispatch", "Dispatched the CVE scan job for base " + shortSha(baseSha)
                    + " and head " + shortSha(headSha) + "; waiting up to " + target.getTimeoutSeconds() + "s");

            WaitOutcome waited = awaitReports(context.runId(), target.getTimeoutSeconds());
            if (waited.failure() != null) {
                return fail(owner, repo, prNumber, waited.failure());
            }
            runService.resumeFromDeploy(context.runId(), null);
            baseScan = waited.scans().get(ScanRole.BASE);
            headScan = waited.scans().get(ScanRole.HEAD);
        }

        // ---- 4. Compare, store, render.
        List<OccurrenceView> base = recorder.occurrences(baseScan.getId());
        List<OccurrenceView> head = recorder.occurrences(headScan.getId());
        ManifestLookup lookup = new ManifestLookup(owner, repo, headSha);
        List<ImpactDraft> drafts = CveImpactComparator.compare(base, head, lookup::presence);
        context.appendStep("cve-impact-compare", base.size() + " finding(s) in base, " + head.size()
                + " in head; " + summarize(drafts));

        CveImpactRecorder.StoredOutput output = recorder.record(new CveImpactRecorder.OutputScope(
                        gitIntegrationId, bot.getId(), owner, repo, null, prNumber, context.runId(),
                        pr == null || pr.getUser() == null ? null : pr.getUser().getLogin(),
                        pr == null ? null : pr.getTitle()),
                drafts, List.of(baseScan.getId(), headScan.getId()));
        CveImpactReport report = recorder.load(output.id(), baseScan.getId(), headScan.getId());

        boolean changes = CveImpactSummaryRenderer.hasChanges(report);
        if (changes || request.commentWhenUnaffected()) {
            postComment(owner, repo, prNumber, CveImpactSummaryRenderer.renderReport(report, request.minSeverity()));
        }
        String summary = output.reference() + ": " + summarize(drafts);
        return Result.success(summary);
    }

    /** What the wait for both reports ended with. */
    record WaitOutcome(Map<ScanRole, SecurityScan> scans, String failure) {
    }

    /**
     * Waits until both reports of the run are stored, the CI job fails, the run is superseded, or
     * {@code timeoutSeconds} pass. Wakes on the {@link DeploymentCallbackNotifier} (upload endpoint,
     * status callback, {@code CiActionPoller}) and re-checks the stored state at least every slice.
     */
    WaitOutcome awaitReports(Long runId, int timeoutSeconds) {
        long deadline = System.nanoTime() + Math.max(1, timeoutSeconds) * 1_000_000_000L;
        boolean ciFinished = false;
        while (true) {
            PrWorkflowRun run = runService.getById(runId);
            if (run.getStatus() == PrWorkflowRunStatus.CANCELLED) {
                throw new WorkflowCancelledException("Run " + runId + " was superseded while waiting for the CVE scan");
            }
            if (run.getStatus() == PrWorkflowRunStatus.FAILED) {
                return new WaitOutcome(Map.of(), "the CI scan job reported a failure"
                        + (run.getSummary() == null ? "." : ": " + run.getSummary()));
            }
            Map<ScanRole, SecurityScan> scans = new EnumMap<>(ScanRole.class);
            for (SecurityScan scan : recorder.scansOfRun(runId)) {
                scans.put(scan.getRole(), scan);
            }
            if (scans.size() == ScanRole.values().length) {
                return new WaitOutcome(scans, null);
            }
            if (ciFinished) {
                return new WaitOutcome(Map.of(), "the CI scan job finished without uploading "
                        + (scans.isEmpty() ? "any report" : "the " + missingRole(scans) + " report") + ".");
            }
            long remainingMillis = (deadline - System.nanoTime()) / 1_000_000L;
            if (remainingMillis <= 0) {
                return new WaitOutcome(Map.of(), "timed out after " + timeoutSeconds
                        + "s waiting for the scan reports (received: "
                        + (scans.isEmpty() ? "none" : scans.keySet().iterator().next().name().toLowerCase(Locale.ROOT))
                        + ").");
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
                return new WaitOutcome(Map.of(), "the CI scan job failed"
                        + (callback.errorMessage() == null ? "." : ": " + callback.errorMessage()));
            }
            if (callback.status() == DeploymentStatus.READY) {
                // Either both uploads are in (the next check sees them), or the CI run finished
                // (CiActionPoller) — then one more check decides whether a report is missing.
                ciFinished = true;
            }
        }
    }

    /**
     * Presence of a fixed finding's package in head, read from the manifest file at the head commit
     * (scans list only vulnerable packages). Lookups are cached per file and capped.
     */
    private final class ManifestLookup {
        private final String owner;
        private final String repo;
        private final String headSha;
        private final Map<String, ManifestFile> files = new HashMap<>();

        ManifestLookup(String owner, String repo, String headSha) {
            this.owner = owner;
            this.repo = repo;
            this.headSha = headSha;
        }

        PackagePresence presence(OccurrenceView occurrence, List<OccurrenceView> headAtLocation) {
            String path = occurrence.manifestPath();
            if (path == null || ReportText.UNKNOWN_LOCATION.equals(path) || occurrence.packageName() == null) {
                return PackagePresence.unknown();
            }
            ManifestFile file = files.get(path);
            if (file == null) {
                if (files.size() >= MAX_MANIFEST_LOOKUPS) {
                    return PackagePresence.unknown();
                }
                file = fetch(path);
                files.put(path, file);
            }
            if (!file.known()) {
                return PackagePresence.unknown();
            }
            if (file.content() == null) {
                return PackagePresence.absent();
            }
            return file.content().toLowerCase(Locale.ROOT).contains(occurrence.packageName().toLowerCase(Locale.ROOT))
                    ? PackagePresence.present(null)
                    : PackagePresence.absent();
        }

        private ManifestFile fetch(String path) {
            try {
                return new ManifestFile(true, client.getFileContent(owner, repo, path, headSha));
            } catch (HttpClientErrorException.NotFound e) {
                return new ManifestFile(true, null);
            } catch (RuntimeException e) {
                log.debug("cve-impact: could not read {} at {}: {}", path, headSha, e.getMessage());
                return new ManifestFile(false, null);
            }
        }
    }

    /**
     * A manifest file at the head commit.
     *
     * @param known   whether the lookup succeeded
     * @param content the file's content; {@code null} when it does not exist at head
     */
    private record ManifestFile(boolean known, String content) {
    }

    private Result fail(String owner, String repo, long prNumber, String reason) {
        postComment(owner, repo, prNumber, CveImpactSummaryRenderer.renderFailed(prNumber, reason));
        return Result.failed(reason);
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

    /** Paths the PR changes, from its unified diff; empty when the diff is unavailable. */
    List<String> changedFiles(String owner, String repo, long prNumber) {
        String diff;
        try {
            diff = client.getPullRequestDiff(owner, repo, prNumber);
        } catch (RuntimeException e) {
            log.debug("cve-impact: diff lookup failed for PR #{}: {}", prNumber, e.getMessage());
            return List.of();
        }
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

    private static String summarize(List<ImpactDraft> drafts) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (ImpactDraft draft : drafts) {
            counts.merge(draft.classification().name().toLowerCase(Locale.ROOT), 1, Integer::sum);
        }
        return counts.isEmpty() ? "no findings" : counts.toString();
    }

    private static String missingRole(Map<ScanRole, SecurityScan> scans) {
        for (ScanRole role : ScanRole.values()) {
            if (!scans.containsKey(role)) {
                return role.name().toLowerCase(Locale.ROOT);
            }
        }
        return "";
    }

    private static String shortSha(String sha) {
        return sha == null ? "?" : sha.length() > 7 ? sha.substring(0, 7) : sha;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : (b != null && !b.isBlank() ? b : null);
    }
}
