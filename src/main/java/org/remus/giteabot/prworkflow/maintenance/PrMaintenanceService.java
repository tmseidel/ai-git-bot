package org.remus.giteabot.prworkflow.maintenance;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.IssueImplementationService;
import org.remus.giteabot.agent.shared.BranchRefs;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.WorkspaceMerge;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.agent.validation.model.CommandResult;
import org.remus.giteabot.agent.validation.model.PullRequestWorkspaceMode;
import org.remus.giteabot.agent.validation.model.WorkspaceResult;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.event.model.BotIdentity;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.prworkflow.PrPayloadHydrator;
import org.remus.giteabot.prworkflow.WorkflowCancelledException;
import org.remus.giteabot.prworkflow.maintenance.model.ConflictedFile;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.prworkflow.review.enrichment.EnrichmentContext;
import org.remus.giteabot.prworkflow.review.enrichment.ReferencedIssuesEnricher;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.repository.model.PullRequestDetails;
import org.remus.giteabot.util.TextSupport;
import org.remus.giteabot.util.WorkspacePaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Core logic of the pr-maintenance workflow (#703), created per bot by
 * {@link PrMaintenanceServiceFactory}.
 *
 * <p>The run checks out the pull request's head branch for pushing back, fetches the history down to
 * the merge base and merges the base branch without committing. Already up to date: a notice, no
 * push. A clean merge: the merge commit is pushed, no AI request. Conflicts: up to
 * {@code maxConflictedFiles} (text) files go to the bot's coding agent, which resolves them exactly
 * as it implements an issue ({@link IssueImplementationService#resolveMergeConflicts}: context
 * rounds, file tools, mandatory validation); afterwards server-side checks — the merge still in
 * progress, no conflict marker left, no unmerged path — decide whether the merge commit is pushed.
 * Binary conflicts are handed over without an AI request. Whenever the run cannot
 * push a safe result it hands the pull request over to a human with a notice that names the
 * conflicted files and mentions the author, the assignees and whoever started the run.</p>
 *
 * <p>Never rewrites history: a merge commit and a plain push. Immediately before the push the head
 * branch on the remote must still be the commit the merge started from; otherwise the run is
 * cancelled ({@link PrMaintenanceHeadMovedException}) and nothing is pushed.</p>
 */
@Slf4j
public class PrMaintenanceService {

    /** The command that starts the workflow by hand, as quoted in notices. */
    static final String COMMAND = "@bot resolve-conflicts";
    static final int MAX_LOGGED_COMMITS = 30;

    private final RepositoryPlatform repositoryPlatform;
    private final RepositoryApiClient repositoryClient;
    /** The bot's coding agent, created only when a merge conflicts. */
    private final Supplier<IssueImplementationService> codingAgent;
    private final WorkspaceService workspaceService;
    private final int historyTimeoutSeconds;

    public PrMaintenanceService(RepositoryPlatform repositoryPlatform,
                                Supplier<IssueImplementationService> codingAgent,
                                WorkspaceService workspaceService,
                                int historyTimeoutSeconds) {
        this.repositoryPlatform = repositoryPlatform;
        this.repositoryClient = repositoryPlatform.getClient();
        this.codingAgent = codingAgent;
        this.workspaceService = workspaceService;
        this.historyTimeoutSeconds = historyTimeoutSeconds;
    }

    /** Inputs resolved from the workflow params by {@link PrMaintenanceWorkflow}. */
    public record Request(PrWorkflowContext context, int maxConflictedFiles) {
    }

    /** Terminal result the workflow maps onto a {@code WorkflowResult}. */
    public record Result(Status status, String summary) {
        public enum Status { SUCCESS, FAILED, SKIPPED }

        public static Result success(String s) { return new Result(Status.SUCCESS, s); }
        public static Result failed(String s)  { return new Result(Status.FAILED, s); }
        public static Result skipped(String s) { return new Result(Status.SKIPPED, s); }
    }

    /** What one run is about; resolved once at the start. */
    private record Target(PrWorkflowContext context, String owner, String repo, long prNumber,
                          String headBranch, String baseBranch, String language) {
    }

    public Result run(Request request) {
        PrWorkflowContext context = request.context();
        WebhookPayload payload = context.payload();
        String owner = payload.getRepository().getOwner().getLogin();
        String repo = payload.getRepository().getName();
        long prNumber = PrPayloadHydrator.resolvePrNumberOrZero(payload);
        String language = context.bot() == null ? null : context.bot().getLanguage();

        String headBranch = PrPayloadHydrator.resolveHeadBranch(repositoryClient, payload, owner, repo, prNumber);
        String baseBranch = resolveBaseBranch(payload, owner, repo, prNumber);
        if (headBranch == null || baseBranch == null) {
            postComment(owner, repo, prNumber, PrMaintenanceSummaryRenderer.renderSkipped(prNumber,
                    BotLanguages.text(language, "prWorkflow.prMaintenance.unresolvedBranches"), language));
            return Result.skipped("Unresolved PR head or base branch");
        }
        Target target = new Target(context, owner, repo, prNumber, headBranch, baseBranch, language);

        try {
            if (isFromFork(target)) {
                postComment(owner, repo, prNumber, PrMaintenanceSummaryRenderer.renderSkipped(prNumber,
                        BotLanguages.text(language, "prWorkflow.prMaintenance.fork", "`" + headBranch + "`"),
                        language));
                return Result.skipped("Fork pull request — the bot does not push to fork branches");
            }
            context.requireActive("before preparing the pr-maintenance workspace");
            WorkspaceResult ws = workspaceService.preparePullRequestWorkspace(repositoryPlatform, owner, repo,
                    headBranch, prNumber, PullRequestWorkspaceMode.PUSH_BACK);
            if (!ws.success()) {
                postComment(owner, repo, prNumber, PrMaintenanceSummaryRenderer.renderFailed(prNumber,
                        BotLanguages.text(language, "prWorkflow.common.workspaceFailed", String.valueOf(ws.error())),
                        language));
                return Result.failed("Workspace preparation failed");
            }
            try (Workspace workspace = ws.workspace()) {
                return maintain(target, workspace, request.maxConflictedFiles());
            }
        } catch (WorkflowCancelledException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("pr-maintenance workflow failed for PR #{} in {}/{}: {}", prNumber, owner, repo,
                    e.getMessage(), e);
            postComment(owner, repo, prNumber, PrMaintenanceSummaryRenderer.renderFailed(prNumber,
                    BotLanguages.text(language, "prWorkflow.common.unexpectedError", String.valueOf(e.getMessage())),
                    language));
            return Result.failed(TextSupport.nullToEmpty(e.getMessage()));
        }
    }

    private Result maintain(Target target, Workspace workspace, int maxConflictedFiles) {
        PrWorkflowContext context = target.context();
        String language = target.language();
        WorkspaceMerge merge = new WorkspaceMerge(workspace, historyTimeoutSeconds);
        String startSha = merge.headSha();
        if (startSha == null) {
            return failed(target, BotLanguages.text(language, "prWorkflow.common.unexpectedError",
                    "cannot read the checked-out commit"), "Cannot read the checked-out commit");
        }

        CommandResult history = merge.fetchHistory(target.baseBranch());
        if (!history.success()) {
            return failed(target, BotLanguages.text(language, "prWorkflow.prMaintenance.historyFailed",
                    "`" + target.baseBranch() + "`", TextSupport.abbreviate(history.output(), 500)),
                    "Fetching the history failed");
        }
        String baseRef = WorkspaceMerge.baseRef(target.baseBranch());
        if (merge.headContains(baseRef)) {
            postComment(target, PrMaintenanceSummaryRenderer.renderUpToDate(target.headBranch(),
                    target.baseBranch(), language));
            context.appendStep("pr-maintenance-merge", "Head already contains " + target.baseBranch());
            return Result.success("Already up to date with " + target.baseBranch());
        }
        String mergeBase = merge.mergeBase(baseRef);
        if (mergeBase == null) {
            return handOver(target, BotLanguages.text(language, "prWorkflow.prMaintenance.reason.noHistory"),
                    List.of(), null, "No common history");
        }

        context.requireActive("before merging the base branch");
        CommandResult merged = merge.merge(baseRef);
        if (!merged.success()) {
            return failed(target, BotLanguages.text(language, "prWorkflow.prMaintenance.mergeFailed",
                    "`" + target.baseBranch() + "`", TextSupport.abbreviate(merged.output(), 500)),
                    "git merge failed");
        }
        List<String> conflicted = merge.unmergedPaths();
        if (conflicted.isEmpty()) {
            context.appendStep("pr-maintenance-merge", "Merged " + target.baseBranch() + " without conflicts");
            if (!push(target, workspace, merge, startSha, mergeMessage(target, null))) {
                return pushFailed(target);
            }
            postComment(target, PrMaintenanceSummaryRenderer.renderMerged(target.headBranch(),
                    target.baseBranch(), language));
            return Result.success("Merged " + target.baseBranch() + " without conflicts");
        }
        context.appendStep("pr-maintenance-merge", conflicted.size() + " conflicted file(s): " + conflicted);
        if (conflicted.size() > maxConflictedFiles) {
            return handOver(target, BotLanguages.text(language, "prWorkflow.prMaintenance.reason.tooManyFiles",
                    String.valueOf(conflicted.size()), String.valueOf(maxConflictedFiles)),
                    conflicted, null, conflicted.size() + " conflicted files exceed maxConflictedFiles");
        }
        return resolveConflicts(target, workspace, merge, startSha, mergeBase, baseRef, conflicted);
    }

    private Result resolveConflicts(Target target, Workspace workspace, WorkspaceMerge merge, String startSha,
                                    String mergeBase, String baseRef, List<String> conflicted) {
        PrWorkflowContext context = target.context();
        String language = target.language();
        List<ConflictedFile> files = new ArrayList<>();
        Map<String, String> contents = new LinkedHashMap<>();
        for (String path : conflicted) {
            String content = readText(workspace.path(), path);
            files.add(new ConflictedFile(path, merge.hasStage(path, WorkspaceMerge.STAGE_HEAD),
                    merge.hasStage(path, WorkspaceMerge.STAGE_BASE), isBinary(content)));
            if (content != null && !isBinary(content)) {
                contents.put(path, content);
            }
        }
        List<String> binary = files.stream().filter(ConflictedFile::binary).map(ConflictedFile::path).toList();
        if (!binary.isEmpty()) {
            return handOver(target, BotLanguages.text(language, "prWorkflow.prMaintenance.reason.binary",
                    paths(binary)), conflicted, null, "Binary conflicts: " + binary);
        }

        String task = PrMaintenancePromptLibrary.kickoff(new PrMaintenancePromptLibrary.KickoffInput(
                target.prNumber(), target.headBranch(), target.baseBranch(), prTitle(target), prBody(target),
                linkedIssues(target), merge.log(mergeBase + "..HEAD", conflicted, MAX_LOGGED_COMMITS),
                merge.log(mergeBase + ".." + baseRef, conflicted, MAX_LOGGED_COMMITS), files, contents));

        context.requireActive("before running the coding agent");
        IssueImplementationService.ConflictResolutionResult resolution;
        try {
            resolution = codingAgent.get().resolveMergeConflicts(workspace, target.owner(), target.repo(),
                    target.prNumber(), prTitle(target), target.headBranch(), task);
        } catch (WorkflowCancelledException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("pr-maintenance: coding agent failed for PR #{}: {}", target.prNumber(), e.getMessage(), e);
            handOver(target, BotLanguages.text(language, "prWorkflow.prMaintenance.reason.aiFailed",
                    TextSupport.abbreviate(String.valueOf(e.getMessage()), 300)), conflicted, null, null);
            return Result.failed("Coding agent failed: " + e.getMessage());
        }
        context.appendStep("pr-maintenance-agent", resolution.success()
                ? "Coding agent finished the resolution" : "Coding agent did not finish the resolution");
        if (!resolution.success()) {
            return handOver(target, BotLanguages.text(language, "prWorkflow.prMaintenance.reason.agentFailed"),
                    conflicted, resolution.summary(), "Coding agent did not finish the resolution");
        }

        String violation = checkResolution(merge, workspace.path(), target.headBranch(), conflicted, language);
        if (violation != null) {
            context.appendStep("pr-maintenance-checks", "Refused: " + violation);
            return handOver(target, violation, conflicted, resolution.summary(), "Resolution refused: " + violation);
        }
        context.appendStep("pr-maintenance-checks", "Resolution passed the checks");

        if (!push(target, workspace, merge, startSha, mergeMessage(target, resolution.summary()))) {
            return pushFailed(target);
        }
        postComment(target, PrMaintenanceSummaryRenderer.renderResolved(target.headBranch(), target.baseBranch(),
                conflicted, resolution.summary(), language));
        return Result.success("Merged " + target.baseBranch() + " and resolved " + conflicted.size()
                + " conflicted file(s)");
    }

    /**
     * The server-side checks before anything is pushed: the checkout is still in the merge on the
     * head branch, no conflicted file still contains a conflict marker, and once every change is
     * staged no unmerged path remains. The coding agent may change other files (e.g. code the merge
     * broke); its validation covers those.
     *
     * @return the (localized) reason the resolution is refused, or {@code null} when it may be pushed
     */
    String checkResolution(WorkspaceMerge merge, Path checkout, String headBranch, List<String> conflicted,
                           String language) {
        if (!merge.mergeInProgressOn(headBranch)) {
            return BotLanguages.text(language, "prWorkflow.prMaintenance.reason.mergeState");
        }
        List<String> withMarkers = conflicted.stream()
                .filter(path -> !ConflictMarkers.lines(readText(checkout, path)).isEmpty())
                .toList();
        if (!withMarkers.isEmpty()) {
            return BotLanguages.text(language, "prWorkflow.prMaintenance.reason.markers", paths(withMarkers));
        }
        CommandResult staged = merge.stage(List.of("."));
        List<String> unmerged = merge.unmergedPaths();
        if (!staged.success() || !unmerged.isEmpty()) {
            return BotLanguages.text(language, "prWorkflow.prMaintenance.reason.unmerged",
                    paths(unmerged.isEmpty() ? conflicted : unmerged));
        }
        return null;
    }

    /**
     * Commits the merge and pushes it without force. Right before the push the remote head branch
     * must still be {@code startSha} and the pull request open; a moved head cancels the run.
     *
     * @return whether the merge commit was pushed
     */
    private boolean push(Target target, Workspace workspace, WorkspaceMerge merge, String startSha, String message) {
        PrWorkflowContext context = target.context();
        context.requireActive("before pushing the merge commit");
        Runnable beforePush = () -> {
            requireHeadUnchanged(target, merge, startSha);
            if (!repositoryClient.isPullRequestOpen(target.owner(), target.repo(), target.prNumber())) {
                throw new IllegalStateException("the pull request is no longer open or its state could not be "
                        + "confirmed; nothing was pushed");
            }
            context.requireActive("before pushing the merge commit");
        };
        boolean pushed = workspace.commitAndPush(target.headBranch(), message, false, beforePush);
        if (!pushed) {
            // A push rejected as non-fast-forward means the branch moved after the check above.
            requireHeadUnchanged(target, merge, startSha);
            return false;
        }
        context.appendStep("pr-maintenance-push", "Pushed the merge commit to " + target.headBranch());
        return true;
    }

    private Result pushFailed(Target target) {
        return failed(target, BotLanguages.text(target.language(), "prWorkflow.prMaintenance.pushFailed"),
                "git commit/push failed");
    }

    private void requireHeadUnchanged(Target target, WorkspaceMerge merge, String startSha) {
        String current = merge.remoteBranchSha(target.headBranch());
        if (!startSha.equals(current)) {
            postComment(target, PrMaintenanceSummaryRenderer.renderHeadMoved(target.headBranch(), COMMAND,
                    target.language()));
            throw new PrMaintenanceHeadMovedException("Head branch " + target.headBranch() + " moved from "
                    + startSha + " to " + current + " during the run; nothing was pushed");
        }
    }

    private Result handOver(Target target, String reason, List<String> conflicted, String agentNote,
                            String summary) {
        postComment(target, PrMaintenanceSummaryRenderer.renderHandOver(target.headBranch(), target.baseBranch(),
                reason, conflicted, agentNote, mentions(target), target.language()));
        target.context().appendStep("pr-maintenance-hand-over", Objects.requireNonNullElse(summary, reason));
        return Result.skipped("Handed over to a human: " + Objects.requireNonNullElse(summary, reason));
    }

    private Result failed(Target target, String reason, String summary) {
        postComment(target, PrMaintenanceSummaryRenderer.renderFailed(target.prNumber(), reason, target.language()));
        target.context().appendStep("pr-maintenance-failed", summary);
        return Result.failed(summary);
    }

    /**
     * The people asked to take over: the pull request's author and assignees and whoever triggered
     * the run (the commenter or the person who assigned the bot) — without the bot itself.
     */
    List<String> mentions(Target target) {
        WebhookPayload payload = target.context().payload();
        List<WebhookPayload.Owner> candidates = new ArrayList<>();
        WebhookPayload.PullRequest pr = payload.getPullRequest();
        if (pr != null) {
            candidates.add(pr.getUser());
            candidates.add(pr.getAssignee());
            if (pr.getAssignees() != null) {
                candidates.addAll(pr.getAssignees());
            }
        }
        if (payload.getComment() != null) {
            candidates.add(payload.getComment().getUser());
        }
        candidates.add(payload.getSender());
        BotIdentity bot = botIdentity(target.owner());
        Set<String> logins = new LinkedHashSet<>();
        for (WebhookPayload.Owner user : candidates) {
            if (user == null || TextSupport.isBlank(user.getLogin()) || (bot != null && bot.is(user))
                    || (bot != null && user.getLogin().equalsIgnoreCase(bot.account().username()))) {
                continue;
            }
            logins.add("@" + user.getLogin());
        }
        return List.copyOf(logins);
    }

    private BotIdentity botIdentity(String owner) {
        try {
            return new BotIdentity(repositoryPlatform.getUser(owner));
        } catch (RuntimeException e) {
            log.debug("Bot account unavailable for the hand-over mentions: {}", e.getMessage());
            return null;
        }
    }

    private boolean isFromFork(Target target) {
        return workspaceService.isAuthoritativePullRequestFromFork(repositoryClient, target.owner(), target.repo(),
                target.headBranch(), target.prNumber());
    }

    private String resolveBaseBranch(WebhookPayload payload, String owner, String repo, long prNumber) {
        WebhookPayload.PullRequest pr = payload.getPullRequest();
        if (pr != null && pr.getBase() != null && !TextSupport.isBlank(pr.getBase().getRef())) {
            return BranchRefs.normalize(pr.getBase().getRef());
        }
        if (prNumber <= 0) {
            return null;
        }
        try {
            return repositoryClient.getPullRequestDetails(owner, repo, prNumber)
                    .map(PullRequestDetails::baseRef)
                    .filter(ref -> !TextSupport.isBlank(ref))
                    .map(BranchRefs::normalize)
                    .orElse(null);
        } catch (RuntimeException e) {
            log.debug("getPullRequestDetails failed for {}/{}#{}: {}", owner, repo, prNumber, e.getMessage());
            return null;
        }
    }

    private static String mergeMessage(Target target, String agentSummary) {
        String message = "Merge branch '" + target.baseBranch() + "' into " + target.headBranch();
        return TextSupport.isBlank(agentSummary) ? message
                : message + "\n\nConflicts resolved by the coding agent:\n" + agentSummary.strip() + "\n";
    }

    private static String prTitle(Target target) {
        WebhookPayload.PullRequest pr = target.context().payload().getPullRequest();
        return pr == null ? null : pr.getTitle();
    }

    private static String prBody(Target target) {
        WebhookPayload.PullRequest pr = target.context().payload().getPullRequest();
        return pr == null ? null : pr.getBody();
    }

    private String linkedIssues(Target target) {
        String body = prBody(target);
        if (TextSupport.isBlank(body)) {
            return null;
        }
        return new ReferencedIssuesEnricher(repositoryClient).enrich(new EnrichmentContext(
                target.owner(), target.repo(), target.prNumber(), null, target.headBranch(), body));
    }

    private static String paths(List<String> paths) {
        return paths.stream().map(path -> "`" + PrMaintenanceSummaryRenderer.code(path) + "`")
                .reduce((a, b) -> a + ", " + b).orElse("");
    }

    /**
     * The file's content decoded as UTF-8 (malformed bytes replaced), or {@code null} when it does
     * not exist or cannot be read.
     */
    private static String readText(Path checkout, String path) {
        try {
            Path file = WorkspacePaths.resolveInsideWorkspace(checkout, path);
            return Files.isRegularFile(file)
                    ? new String(Files.readAllBytes(file), StandardCharsets.UTF_8) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Binary content: a NUL character, the same heuristic Git uses. */
    private static boolean isBinary(String content) {
        return content != null && content.indexOf('\0') >= 0;
    }

    private void postComment(Target target, String body) {
        postComment(target.owner(), target.repo(), target.prNumber(), body);
    }

    private void postComment(String owner, String repo, long prNumber, String body) {
        try {
            repositoryClient.postPullRequestComment(owner, repo, prNumber, body);
        } catch (RuntimeException e) {
            log.warn("Failed to post pr-maintenance comment on PR #{}: {}", prNumber, e.getMessage());
        }
    }
}
