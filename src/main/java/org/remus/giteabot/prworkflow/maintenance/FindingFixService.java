package org.remus.giteabot.prworkflow.maintenance;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.IssueImplementationService;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.WorkspaceMerge;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.agent.validation.model.PullRequestWorkspaceMode;
import org.remus.giteabot.agent.validation.model.WorkspaceResult;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.prworkflow.PrPayloadHydrator;
import org.remus.giteabot.prworkflow.WorkflowCancelledException;
import org.remus.giteabot.prworkflow.maintenance.PrMaintenanceService.Result;
import org.remus.giteabot.prworkflow.maintenance.model.RefusedReference;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.review.structured.PublishedReviewLookup;
import org.remus.giteabot.review.structured.model.PublishedFinding;
import org.remus.giteabot.util.TextSupport;
import org.remus.giteabot.util.WorkspacePaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * {@code @bot fix <finding-ref> [<finding-ref> …]} of the pr-maintenance workflow (#723): the bot's
 * coding agent fixes agentic-review findings on the pull request's head branch, and the fix is
 * pushed as one commit.
 *
 * <p>Each reference is resolved through {@link PublishedReviewLookup} for this repository and pull
 * request on the bot's Git host: the finding may have been published by any bot whose Git
 * integration talks to the same host (a review bot reviews, a coding bot fixes). References that
 * are no finding ({@code O12}, {@code O12-A}) or no published, active finding here (unknown,
 * withdrawn, another pull request, repository or host) are refused in the reply. More references than {@code maxFindingsPerFix}, no fixable reference
 * left, or a fork pull request: a reply and no AI request.</p>
 *
 * <p>The fix is done by the coding agent exactly as it implements an issue
 * ({@link IssueImplementationService#fixReviewFindings}: context rounds, file tools, mandatory
 * validation). Server-side checks decide whether anything is pushed: the agent finished (with
 * validation enabled, only after it passed), the checkout is still on the head branch's commit
 * the run started from, the workspace has changes, and no changed file contains conflict markers.
 * Then one commit ({@code Fix O12-F3: <title>}) is pushed without force; immediately before the
 * push the remote head branch must still be the commit the run started from, otherwise the run is
 * cancelled ({@link PrMaintenanceHeadMovedException}) and nothing is pushed. The push fires the
 * usual synchronize event, so the regular review re-checks the fix.</p>
 */
@Slf4j
public class FindingFixService {

    /** Finding references as {@code @bot fix} names them ({@code O12-F3}). */
    private static final Pattern FINDING_REFERENCE = Pattern.compile("O[1-9][0-9]*-F[1-9][0-9]*",
            Pattern.CASE_INSENSITIVE);
    static final int MAX_SUBJECT_TITLE_CHARS = 72;

    private final RepositoryPlatform repositoryPlatform;
    private final RepositoryApiClient repositoryClient;
    /** The bot's coding agent, created only when at least one finding is fixed. */
    private final Supplier<IssueImplementationService> codingAgent;
    private final WorkspaceService workspaceService;
    private final PublishedReviewLookup reviewLookup;
    /** The Git integrations on the bot's host, whose bots' findings may be fixed. */
    private final Set<Long> hostIntegrationIds;
    private final int gitTimeoutSeconds;

    /**
     * @param hostIntegrationIds the ids of the Git integrations on the same host as the bot's own
     */
    public FindingFixService(RepositoryPlatform repositoryPlatform,
                             Supplier<IssueImplementationService> codingAgent,
                             WorkspaceService workspaceService,
                             PublishedReviewLookup reviewLookup,
                             Set<Long> hostIntegrationIds,
                             int gitTimeoutSeconds) {
        this.repositoryPlatform = repositoryPlatform;
        this.repositoryClient = repositoryPlatform.getClient();
        this.codingAgent = codingAgent;
        this.workspaceService = workspaceService;
        this.reviewLookup = reviewLookup;
        this.hostIntegrationIds = hostIntegrationIds == null ? Set.of() : Set.copyOf(hostIntegrationIds);
        this.gitTimeoutSeconds = gitTimeoutSeconds;
    }

    /**
     * @param references  the references the command named, upper case, without duplicates
     * @param maxFindings the {@code maxFindingsPerFix} limit
     */
    public record Request(PrWorkflowContext context, List<String> references, int maxFindings) {
        public Request {
            references = references == null ? List.of() : List.copyOf(references);
        }
    }

    /** What one run is about; resolved once at the start. */
    private record Target(PrWorkflowContext context, String owner, String repo, long prNumber,
                          String headBranch, String language, String command) {
    }

    /** The references split into findings to fix and refused ones. */
    private record Resolution(List<PublishedFinding> findings, List<RefusedReference> refused) {
    }

    public Result run(Request request) {
        PrWorkflowContext context = request.context();
        WebhookPayload payload = context.payload();
        String owner = payload.getRepository().getOwner().getLogin();
        String repo = payload.getRepository().getName();
        long prNumber = PrPayloadHydrator.resolvePrNumberOrZero(payload);
        String language = context.bot() == null ? null : context.bot().getLanguage();
        String command = "@bot fix " + String.join(" ", request.references());

        if (request.references().size() > request.maxFindings()) {
            postComment(owner, repo, prNumber, PrMaintenanceSummaryRenderer.renderTooManyFindings(
                    request.references().size(), request.maxFindings(), language));
            context.appendStep("pr-maintenance-fix-refused", request.references().size()
                    + " references exceed maxFindingsPerFix " + request.maxFindings());
            return Result.skipped(request.references().size() + " references exceed maxFindingsPerFix");
        }
        Resolution resolution = resolve(owner, repo, prNumber, request.references(), language);
        context.appendStep("pr-maintenance-fix-references", resolution.findings().size() + " finding(s) to fix, "
                + resolution.refused().size() + " refused: " + request.references());
        if (resolution.findings().isEmpty()) {
            postComment(owner, repo, prNumber, PrMaintenanceSummaryRenderer.renderNothingToFix(
                    resolution.refused(), language));
            return Result.skipped("No fixable finding among " + request.references());
        }

        String headBranch = PrPayloadHydrator.resolveHeadBranch(repositoryClient, payload, owner, repo, prNumber);
        if (headBranch == null) {
            postComment(owner, repo, prNumber, PrMaintenanceSummaryRenderer.renderSkipped(prNumber,
                    BotLanguages.text(language, "prWorkflow.prMaintenance.unresolvedBranches"), language));
            return Result.skipped("Unresolved PR head branch");
        }
        Target target = new Target(context, owner, repo, prNumber, headBranch, language, command);
        try {
            if (workspaceService.isAuthoritativePullRequestFromFork(repositoryClient, owner, repo, headBranch,
                    prNumber)) {
                postComment(target, PrMaintenanceSummaryRenderer.renderSkipped(prNumber,
                        BotLanguages.text(language, "prWorkflow.prMaintenance.fork", "`" + headBranch + "`"),
                        language));
                return Result.skipped("Fork pull request — the bot does not push to fork branches");
            }
            context.requireActive("before preparing the finding-fix workspace");
            WorkspaceResult ws = workspaceService.preparePullRequestWorkspace(repositoryPlatform, owner, repo,
                    headBranch, prNumber, PullRequestWorkspaceMode.PUSH_BACK);
            if (!ws.success()) {
                postComment(target, PrMaintenanceSummaryRenderer.renderFailed(prNumber,
                        BotLanguages.text(language, "prWorkflow.common.workspaceFailed", String.valueOf(ws.error())),
                        language));
                return Result.failed("Workspace preparation failed");
            }
            try (Workspace workspace = ws.workspace()) {
                return fix(target, workspace, resolution);
            }
        } catch (WorkflowCancelledException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("pr-maintenance fix failed for PR #{} in {}/{}: {}", prNumber, owner, repo, e.getMessage(), e);
            postComment(target, PrMaintenanceSummaryRenderer.renderFailed(prNumber,
                    BotLanguages.text(language, "prWorkflow.common.unexpectedError", String.valueOf(e.getMessage())),
                    language));
            return Result.failed(TextSupport.nullToEmpty(e.getMessage()));
        }
    }

    private Resolution resolve(String owner, String repo, long prNumber, List<String> references, String language) {
        List<PublishedFinding> findings = new ArrayList<>();
        List<RefusedReference> refused = new ArrayList<>();
        for (String reference : references) {
            if (!FINDING_REFERENCE.matcher(reference).matches()) {
                refused.add(new RefusedReference(reference,
                        BotLanguages.text(language, "prWorkflow.prMaintenance.fix.refused.notAFinding")));
                continue;
            }
            Optional<PublishedFinding> finding = reviewLookup.finding(hostIntegrationIds, owner, repo, prNumber,
                    reference);
            if (finding.isPresent()) {
                // An older reference can name the same finding.
                if (!findings.contains(finding.get())) {
                    findings.add(finding.get());
                }
            } else {
                refused.add(new RefusedReference(reference,
                        BotLanguages.text(language, "prWorkflow.prMaintenance.fix.refused.unknown")));
            }
        }
        return new Resolution(List.copyOf(findings), List.copyOf(refused));
    }

    private Result fix(Target target, Workspace workspace, Resolution resolution) {
        PrWorkflowContext context = target.context();
        String language = target.language();
        List<PublishedFinding> findings = resolution.findings();
        WorkspaceMerge git = new WorkspaceMerge(workspace, gitTimeoutSeconds);
        String startSha = git.headSha();
        if (startSha == null) {
            return failed(target, BotLanguages.text(language, "prWorkflow.common.unexpectedError",
                    "cannot read the checked-out commit"), "Cannot read the checked-out commit");
        }

        String task = FindingFixPromptLibrary.kickoff(new FindingFixPromptLibrary.KickoffInput(target.prNumber(),
                target.headBranch(), prTitle(target), prBody(target), findings, diff(target)));
        context.requireActive("before running the coding agent");
        IssueImplementationService.PullRequestEditResult result;
        try {
            result = codingAgent.get().fixReviewFindings(workspace, target.owner(), target.repo(),
                    target.prNumber(), prTitle(target), target.headBranch(), task);
        } catch (WorkflowCancelledException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("pr-maintenance fix: coding agent failed for PR #{}: {}", target.prNumber(), e.getMessage(), e);
            notFixed(target, resolution, BotLanguages.text(language, "prWorkflow.prMaintenance.reason.aiFailed",
                    TextSupport.abbreviate(String.valueOf(e.getMessage()), 300)), null);
            return Result.failed("Coding agent failed: " + e.getMessage());
        }
        context.appendStep("pr-maintenance-fix-agent", result.success()
                ? "Coding agent finished the fix" : "Coding agent did not finish the fix");
        if (!result.success()) {
            return notFixed(target, resolution, BotLanguages.text(language,
                    "prWorkflow.prMaintenance.fix.reason.agentFailed"), result.summary());
        }

        String violation = checkFix(git, workspace, target.headBranch(), startSha, language);
        if (violation != null) {
            context.appendStep("pr-maintenance-fix-checks", "Refused: " + violation);
            return notFixed(target, resolution, violation, result.summary());
        }
        context.appendStep("pr-maintenance-fix-checks", "Fix passed the checks");

        if (!push(target, workspace, git, startSha, commitMessage(findings, result.summary()))) {
            return failed(target, BotLanguages.text(language, "prWorkflow.prMaintenance.fix.pushFailed"),
                    "git commit/push failed");
        }
        String commitSha = git.headSha();
        String commitUrl = repositoryPlatform.getCommitWebUrl(target.owner(), target.repo(), commitSha)
                .orElse(null);
        postComment(target, PrMaintenanceSummaryRenderer.renderFixed(findings, target.headBranch(), commitSha,
                commitUrl, result.summary(), resolution.refused(), language));
        return Result.success("Fixed " + findings.stream().map(PublishedFinding::reference).toList()
                + " in " + commitSha);
    }

    /**
     * The server-side checks before anything is pushed: the checkout is still on the head branch
     * at the commit the run started from (the agent neither committed nor switched branches), the
     * workspace has changes, and no changed file contains a conflict marker.
     *
     * @return the (localized) reason the fix is refused, or {@code null} when it may be pushed
     */
    String checkFix(WorkspaceMerge git, Workspace workspace, String headBranch, String startSha, String language) {
        if (!headBranch.equals(git.currentBranch()) || !startSha.equals(git.headSha())) {
            return BotLanguages.text(language, "prWorkflow.prMaintenance.fix.reason.branchState");
        }
        List<String> changed = workspace.listChangedFiles();
        if (changed.isEmpty()) {
            return BotLanguages.text(language, "prWorkflow.prMaintenance.fix.reason.noChanges");
        }
        List<String> withMarkers = changed.stream()
                .filter(path -> !ConflictMarkers.lines(readText(workspace.path(), path)).isEmpty())
                .toList();
        if (!withMarkers.isEmpty()) {
            return BotLanguages.text(language, "prWorkflow.prMaintenance.fix.reason.markers",
                    String.join(", ", withMarkers.stream()
                            .map(path -> "`" + PrMaintenanceSummaryRenderer.code(path) + "`").toList()));
        }
        return null;
    }

    /**
     * Commits the fix and pushes it without force. Right before the push the remote head branch
     * must still be {@code startSha} and the pull request open; a moved head cancels the run.
     */
    private boolean push(Target target, Workspace workspace, WorkspaceMerge git, String startSha, String message) {
        PrWorkflowContext context = target.context();
        context.requireActive("before pushing the fix");
        Runnable beforePush = () -> {
            requireHeadUnchanged(target, git, startSha);
            if (!repositoryClient.isPullRequestOpen(target.owner(), target.repo(), target.prNumber())) {
                throw new IllegalStateException("the pull request is no longer open or its state could not be "
                        + "confirmed; nothing was pushed");
            }
            context.requireActive("before pushing the fix");
        };
        boolean pushed = workspace.commitAndPush(target.headBranch(), message, false, beforePush);
        if (!pushed) {
            // A push rejected as non-fast-forward means the branch moved after the check above.
            requireHeadUnchanged(target, git, startSha);
            return false;
        }
        context.appendStep("pr-maintenance-fix-push", "Pushed the fix to " + target.headBranch());
        return true;
    }

    private void requireHeadUnchanged(Target target, WorkspaceMerge git, String startSha) {
        String current = git.remoteBranchSha(target.headBranch());
        if (!startSha.equals(current)) {
            postComment(target, PrMaintenanceSummaryRenderer.renderFixHeadMoved(target.headBranch(),
                    target.command(), target.language()));
            throw new PrMaintenanceHeadMovedException("Head branch " + target.headBranch() + " moved from "
                    + startSha + " to " + current + " during the fix; nothing was pushed");
        }
    }

    private Result notFixed(Target target, Resolution resolution, String reason, String agentNote) {
        postComment(target, PrMaintenanceSummaryRenderer.renderNotFixed(resolution.findings(), reason, agentNote,
                resolution.refused(), target.language()));
        target.context().appendStep("pr-maintenance-fix-not-fixed", reason);
        return Result.skipped("Not fixed: " + reason);
    }

    private Result failed(Target target, String reason, String summary) {
        postComment(target, PrMaintenanceSummaryRenderer.renderFailed(target.prNumber(), reason, target.language()));
        target.context().appendStep("pr-maintenance-fix-failed", summary);
        return Result.failed(summary);
    }

    /**
     * {@code Fix O12-F3: <title>} for one finding; for several, {@code Fix O12-F3, O12-F5} with one
     * line per finding in the body. The agent's summary follows.
     */
    static String commitMessage(List<PublishedFinding> findings, String agentSummary) {
        StringBuilder message = new StringBuilder("Fix ");
        if (findings.size() == 1) {
            message.append(findings.getFirst().reference()).append(": ").append(subjectTitle(findings.getFirst()));
        } else {
            message.append(String.join(", ", findings.stream().map(PublishedFinding::reference).toList()))
                    .append("\n");
            for (PublishedFinding finding : findings) {
                message.append("\n- ").append(finding.reference()).append(": ").append(subjectTitle(finding));
            }
        }
        if (!TextSupport.isBlank(agentSummary)) {
            message.append("\n\n").append(agentSummary.strip());
        }
        return message.append("\n").toString();
    }

    private static String subjectTitle(PublishedFinding finding) {
        return TextSupport.abbreviate(TextSupport.collapseWhitespace(TextSupport.nullToEmpty(finding.title())),
                MAX_SUBJECT_TITLE_CHARS);
    }

    private String diff(Target target) {
        try {
            return repositoryClient.getPullRequestDiff(target.owner(), target.repo(), target.prNumber());
        } catch (RuntimeException e) {
            log.debug("getPullRequestDiff failed for {}/{}#{}: {}", target.owner(), target.repo(),
                    target.prNumber(), e.getMessage());
            return null;
        }
    }

    private static String prTitle(Target target) {
        WebhookPayload.PullRequest pr = target.context().payload().getPullRequest();
        return pr == null ? null : pr.getTitle();
    }

    private static String prBody(Target target) {
        WebhookPayload.PullRequest pr = target.context().payload().getPullRequest();
        return pr == null ? null : pr.getBody();
    }

    /** The file's content as UTF-8, or {@code null} when it does not exist (deleted) or cannot be read. */
    private static String readText(Path checkout, String path) {
        try {
            Path file = WorkspacePaths.resolveInsideWorkspace(checkout, path);
            return Files.isRegularFile(file) ? new String(Files.readAllBytes(file), StandardCharsets.UTF_8) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void postComment(Target target, String body) {
        postComment(target.owner(), target.repo(), target.prNumber(), body);
    }

    private void postComment(String owner, String repo, long prNumber, String body) {
        try {
            repositoryClient.postPullRequestComment(owner, repo, prNumber, body);
        } catch (RuntimeException e) {
            log.warn("Failed to post pr-maintenance fix comment on PR #{}: {}", prNumber, e.getMessage());
        }
    }
}
