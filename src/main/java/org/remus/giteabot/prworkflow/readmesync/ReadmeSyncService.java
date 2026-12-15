package org.remus.giteabot.prworkflow.readmesync;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.agent.validation.model.PullRequestWorkspaceMode;
import org.remus.giteabot.agent.validation.model.WorkspaceResult;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.prworkflow.PrPayloadHydrator;
import org.remus.giteabot.prworkflow.WorkflowCancelledException;
import org.remus.giteabot.prworkflow.WorkflowToolSurface;
import org.remus.giteabot.prworkflow.WorkflowToolSurfaceFactory;
import org.remus.giteabot.prworkflow.e2e.model.SuiteLifecycleMode;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.systemsettings.entity.SystemPrompt;
import org.remus.giteabot.util.GlobSet;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Core business logic of the readme-sync workflow. Not a Spring singleton —
 * instances are created per-bot by {@link ReadmeSyncServiceFactory} with the
 * bot's own {@link AiClient} and {@link RepositoryApiClient}, mirroring
 * {@code UnitTestService}.
 *
 * <p>The flow is: clone the PR head branch, hand the diff + the current content
 * of the in-scope Markdown documentation to the {@link ReadmeSyncAgent} (which
 * applies documentation changes directly into the checkout via the guarded
 * {@code doc-write} / {@code doc-delete} tools), enforce the documentation
 * scope again as a pre-commit guard, apply the configured
 * {@link SuiteLifecycleMode lifecycle} and post a single Markdown summary
 * comment.</p>
 *
 * <p>Unlike the E2E / unit-test workflows there is no persisted suite entity,
 * so no database migration is required — the set of changed documentation
 * files is tracked in the {@link ReadmeSyncToolContext} and the lifecycle
 * promotion is driven off the live workspace diff.</p>
 *
 * <p>The comments are posted in the bot's response language; the follow-up PR title and the
 * commit message stay English.</p>
 */
@Slf4j
public class ReadmeSyncService {

    static final int MAX_DIFF_CHARS_FOR_CONTEXT = 60_000;
    static final int MAX_DOC_CONTEXT_CHARS = 120_000;
    static final int MAX_DOC_FILES_IN_CONTEXT = 40;
    static final int MAX_SINGLE_DOC_CHARS = 20_000;

    private final RepositoryPlatform repositoryPlatform;
    private final RepositoryApiClient repositoryClient;
    private final AiClient aiClient;
    private final SystemPrompt systemPrompt;
    private final WorkspaceService workspaceService;
    private final ReadmeSyncAgent agent;
    /** Builds the run's tool surface (own tools + the bot's selected read-only catalogue tools). */
    private final WorkflowToolSurfaceFactory surfaceFactory;

    public ReadmeSyncService(RepositoryPlatform repositoryPlatform,
                             AiClient aiClient,
                             SystemPrompt systemPrompt,
                             WorkspaceService workspaceService,
                             ReadmeSyncAgent agent,
                             WorkflowToolSurfaceFactory surfaceFactory) {
        this.repositoryPlatform = repositoryPlatform;
        this.repositoryClient = repositoryPlatform.getClient();
        this.aiClient = aiClient;
        this.systemPrompt = systemPrompt;
        this.workspaceService = workspaceService;
        this.agent = agent;
        this.surfaceFactory = surfaceFactory;
    }

    /** Inputs resolved from the workflow params by {@link ReadmeSyncWorkflow}. */
    public record Request(PrWorkflowContext context,
                          GlobSet includeGlobs,
                          SuiteLifecycleMode lifecycleMode,
                          String userGuidance) {
    }

    /**
     * Terminal result the workflow maps onto a {@code WorkflowResult}.
     *
     * @param reason the failure as posted on the PR, in the bot's language; {@code null} when the
     *               English {@code summary} is posted as it is
     */
    public record Result(Status status, String summary, LocalizedText reason) {
        public enum Status { SUCCESS, FAILED, SKIPPED }

        public Result(Status status, String summary) {
            this(status, summary, null);
        }

        public static Result success(String s) { return new Result(Status.SUCCESS, s); }
        public static Result failed(String s)  { return new Result(Status.FAILED, s); }
        public static Result failed(LocalizedText reason) { return new Result(Status.FAILED, reason.english(), reason); }
        public static Result skipped(String s) { return new Result(Status.SKIPPED, s); }

        /** The text posted on the PR for this result. */
        String posted(String language) {
            return reason == null ? summary : reason.in(language);
        }
    }

    public Result run(Request request) {
        PrWorkflowContext context = request.context();
        WebhookPayload payload = context.payload();
        String owner = payload.getRepository().getOwner().getLogin();
        String repo = payload.getRepository().getName();
        long prNumber = PrPayloadHydrator.resolvePrNumberOrZero(payload);
        String prTitle = payload.getPullRequest() == null ? null : payload.getPullRequest().getTitle();
        String prBody = payload.getPullRequest() == null ? null : payload.getPullRequest().getBody();
        String language = context.bot() == null ? null : context.bot().getLanguage();

        if (request.includeGlobs().isEmpty()) {
            postComment(owner, repo, prNumber, ReadmeSyncSummaryRenderer.renderSkipped(prNumber,
                    BotLanguages.text(language, "prWorkflow.readmeSync.noPatterns"), language));
            return Result.skipped("No include patterns configured");
        }

        String diff = repositoryClient.getPullRequestDiff(owner, repo, prNumber);
        if (diff == null || diff.isBlank()) {
            postComment(owner, repo, prNumber,
                    ReadmeSyncSummaryRenderer.renderSkipped(prNumber,
                            BotLanguages.text(language, "prWorkflow.common.noDiff"), language));
            return Result.skipped("No diff");
        }

        String headBranch = PrPayloadHydrator.resolveHeadBranch(repositoryClient, payload, owner, repo, prNumber);
        if (headBranch == null) {
            // Never fall back to the default branch: this workflow clones the head
            // branch and (in commit/offer modes) pushes to it. Cloning/committing the
            // wrong branch would write docs to the default branch. Skip instead.
            log.warn("readme-sync: could not resolve PR head branch for PR #{} in {}/{} — skipping",
                    prNumber, owner, repo);
            postComment(owner, repo, prNumber, ReadmeSyncSummaryRenderer.renderSkipped(prNumber,
                    BotLanguages.text(language, "prWorkflow.readmeSync.unresolvedHead"), language));
            return Result.skipped("Unresolved PR head branch");
        }

        String generatedDiff = null;
        try {
            if (request.lifecycleMode() == SuiteLifecycleMode.OFFER_AS_PR
                    && workspaceService.isAuthoritativePullRequestFromFork(
                            repositoryClient, owner, repo, headBranch, prNumber)) {
                postComment(owner, repo, prNumber, ReadmeSyncSummaryRenderer.renderFailed(prNumber,
                        BotLanguages.text(language, "prWorkflow.common.forkOfferNotSupported"), language));
                return Result.failed("offer-as-pr is not supported for fork pull requests");
            }
            context.requireActive("before preparing readme-sync workspace");
            WorkspaceResult ws = request.lifecycleMode() == SuiteLifecycleMode.COMMIT_TO_PR
                    ? workspaceService.preparePullRequestWorkspace(
                            repositoryPlatform, owner, repo, headBranch, prNumber,
                            PullRequestWorkspaceMode.PUSH_BACK)
                    : workspaceService.prepareWorkspace(
                            repositoryPlatform, owner, repo, headBranch, prNumber);
            if (!ws.success()) {
                postComment(owner, repo, prNumber, ReadmeSyncSummaryRenderer.renderFailed(prNumber,
                        BotLanguages.text(language, "prWorkflow.common.workspaceFailed", String.valueOf(ws.error())),
                        language));
                return Result.failed("Workspace preparation failed");
            }
            try (Workspace workspace = ws.workspace()) {
                postComment(owner, repo, prNumber, ReadmeSyncSummaryRenderer.renderStarting(
                        prNumber, request.includeGlobs().patterns(), request.lifecycleMode(), language));
                context.appendStep("readme-sync-start",
                        "Checking documentation drift (patterns=" + request.includeGlobs()
                                + ", lifecycle=" + request.lifecycleMode().key() + ")");

                ReadmeSyncToolContext toolContext = new ReadmeSyncToolContext(workspace.path(), request.includeGlobs());
                WorkflowToolSurface surface = surfaceFactory.create(request.context().bot(), repositoryClient,
                        ReadmeSyncAgent.WORKFLOW_TOOLS, owner, repo, prNumber, workspace);
                String kickoff = buildKickoffMessage(workspace.path(), request, prTitle, prBody, diff);

                context.requireActive("before running readme-sync agent");
                ReadmeSyncAgent.Result authored = agent.write(
                        aiClient, surface, toolContext, kickoff, systemPrompt);

                if (!toolContext.touchedAnything()) {
                    postReviewComment(owner, repo, prNumber, ReadmeSyncSummaryRenderer.renderCompletion(
                            prNumber, toolContext, false, null, authored.finalAssistantText(), language));
                    context.appendStep("readme-sync-agent", "No documentation changes needed");
                    return Result.success("No documentation changes needed");
                }
                context.appendStep("readme-sync-agent",
                        "Applied " + toolContext.changeCount() + " documentation change(s)");

                // Pre-commit guard (defence-in-depth behind the write-time guard):
                // re-verify every changed file is inside the configured documentation
                // scope. If anything else was touched we must not push it.
                List<String> offending = workspace.listChangedFiles().stream()
                        .filter(p -> !DocPathGuard.isAllowedDocPath(request.includeGlobs(), p))
                        .toList();
                if (!offending.isEmpty()) {
                    log.warn("Aborting readme-sync commit for PR #{}: changed files outside documentation "
                            + "scope {}: {}", prNumber, request.includeGlobs(), offending);
                    postReviewComment(owner, repo, prNumber, ReadmeSyncSummaryRenderer.renderFailed(prNumber,
                            BotLanguages.text(language, "prWorkflow.readmeSync.outOfScope", String.valueOf(offending)),
                            language));
                    context.appendStep("readme-sync-commit", "Aborted — out-of-scope files: " + offending);
                    return Result.failed("Out-of-scope files changed");
                }

                if (request.lifecycleMode() != SuiteLifecycleMode.EPHEMERAL) {
                    generatedDiff = workspace.stagedDiff();
                }
                Result result = applyLifecycle(context, owner, repo, prNumber, headBranch, workspace, request,
                        toolContext, language);
                if (result.status() == Result.Status.FAILED) {
                    postComment(owner, repo, prNumber, ReadmeSyncSummaryRenderer.renderFailedWithDiff(prNumber,
                            result.posted(language), generatedDiff, language));
                }
                return result;
            }
        } catch (WorkflowCancelledException e) {
            if (generatedDiff != null) {
                postComment(owner, repo, prNumber,
                        ReadmeSyncSummaryRenderer.renderFailedWithDiff(prNumber, e.getMessage(), generatedDiff, language));
            }
            throw e;
        } catch (RuntimeException e) {
            log.warn("readme-sync workflow failed for PR #{} in {}/{}: {}",
                    prNumber, owner, repo, e.getMessage(), e);
            postComment(owner, repo, prNumber, ReadmeSyncSummaryRenderer.renderFailedWithDiff(prNumber,
                    BotLanguages.text(language, "prWorkflow.common.unexpectedError", String.valueOf(e.getMessage())),
                    generatedDiff, language));
            return Result.failed(e.getMessage());
        }
    }

    private Result applyLifecycle(PrWorkflowContext context, String owner, String repo, long prNumber,
                                  String headBranch, Workspace workspace, Request request,
                                  ReadmeSyncToolContext toolContext, String language) {
        SuiteLifecycleMode mode = request.lifecycleMode();

        if (mode == SuiteLifecycleMode.EPHEMERAL) {
            // Report-only: do not commit. The changes stay in the (soon-discarded)
            // workspace; the comment lists what would change.
            postReviewComment(owner, repo, prNumber, ReadmeSyncSummaryRenderer.renderCompletion(
                    prNumber, toolContext, false,
                    BotLanguages.text(language, "prWorkflow.common.reportOnly"), null, language));
            context.appendStep("readme-sync-commit", "Report-only (ephemeral) — nothing committed");
            return Result.success(toolContext.changeCount() + " documentation change(s) proposed (report-only)");
        }

        context.requireActive("before committing documentation changes");
        Runnable beforeWrite = () -> {
            if (!repositoryClient.isPullRequestOpen(owner, repo, prNumber)) {
                throw new IllegalStateException("PR is no longer open or its state could not be confirmed; "
                        + "documentation publication stopped");
            }
            context.requireActive("before publishing documentation changes");
        };

        if (mode == SuiteLifecycleMode.OFFER_AS_PR) {
            String workBranch = "ai-docs/pr-" + prNumber + "-" + System.currentTimeMillis();
            boolean pushed = workspace.commitAndPush(workBranch,
                    "docs: sync documentation for PR #" + prNumber, true, beforeWrite);
            if (!pushed) {
                context.appendStep("readme-sync-commit", "commit/push failed for branch " + workBranch);
                return Result.failed(LocalizedText.of("prWorkflow.common.pushFailed"));
            }
            beforeWrite.run();
            Long followUp;
            try {
                followUp = repositoryClient.createPullRequest(owner, repo,
                        "Sync documentation for PR #" + prNumber,
                        BotLanguages.text(language, "prWorkflow.readmeSync.prBody", String.valueOf(prNumber)),
                        workBranch, headBranch);
            } catch (RuntimeException e) {
                log.warn("readme-sync: createPullRequest failed for PR #{}: {}", prNumber, e.getMessage());
                context.appendStep("readme-sync-commit", "follow-up PR creation failed: " + e.getMessage());
                return Result.failed(LocalizedText.of("prWorkflow.common.followUpFailed"));
            }
            if (followUp == null) {
                context.appendStep("readme-sync-commit", "follow-up PR creation returned no PR number");
                return Result.failed(LocalizedText.of("prWorkflow.common.followUpFailed"));
            }
            String target = BotLanguages.text(language, "prWorkflow.common.followUpTarget",
                    String.valueOf(followUp), "`" + headBranch + "`");
            postReviewComment(owner, repo, prNumber, ReadmeSyncSummaryRenderer.renderCompletion(
                    prNumber, toolContext, true, target, null, language));
            context.appendStep("readme-sync-commit",
                    "offer-as-pr — pushed " + workBranch + ", opened PR #" + followUp);
            return Result.success(toolContext.changeCount() + " documentation change(s) offered as a follow-up PR");
        }

        // COMMIT_TO_PR (default): commit straight onto the PR head branch.
        boolean committed = workspace.commitAndPush(headBranch,
                "docs: sync documentation for PR #" + prNumber, false, beforeWrite);
        if (committed) {
            postReviewComment(owner, repo, prNumber, ReadmeSyncSummaryRenderer.renderCompletion(
                    prNumber, toolContext, true,
                    BotLanguages.text(language, "prWorkflow.common.committedTo", "`" + headBranch + "`"), null, language));
        }
        context.appendStep("readme-sync-commit",
                committed ? "Committed documentation changes to " + headBranch : "Commit skipped / failed");
        return committed
                ? Result.success(toolContext.changeCount() + " documentation change(s) committed to PR")
                : Result.failed(LocalizedText.of("prWorkflow.common.pushFailed"));
    }

    String buildKickoffMessage(Path workspace, Request request, String prTitle, String prBody, String diff) {
        String truncatedDiff = diff.length() > MAX_DIFF_CHARS_FOR_CONTEXT
                ? diff.substring(0, MAX_DIFF_CHARS_FOR_CONTEXT) + "\n...(diff truncated)"
                : diff;
        StringBuilder sb = new StringBuilder(8192);
        sb.append("""
                Review the following pull request for documentation drift and update the \
                in-scope Markdown documentation if the code changes made it inaccurate.
                
                """);
        sb.append("Title: ").append(prTitle == null ? "(none)" : prTitle).append('\n');
        if (prBody != null && !prBody.isBlank()) {
            sb.append("Description:\n").append(prBody).append('\n');
        }
        if (request.userGuidance() != null && !request.userGuidance().isBlank()) {
            sb.append("\nAdditional operator guidance for this run:\n")
                    .append(request.userGuidance().trim()).append('\n');
        }
        sb.append("\nUnified diff:\n```diff\n").append(truncatedDiff).append("\n```\n\n");

        appendInScopeDocs(sb, workspace, request.includeGlobs());

        sb.append("\nApply the necessary documentation changes now via `doc-write` / `doc-delete`. "
                + "When finished (or if no change is needed), reply with a final `DONE` line.");
        return sb.toString();
    }

    private void appendInScopeDocs(StringBuilder sb, Path workspace, GlobSet includeGlobs) {
        List<String> docs = findInScopeDocs(workspace, includeGlobs);
        if (docs.isEmpty()) {
            sb.append("There are currently no documentation files in scope. You may create new ones "
                    + "matching the configured patterns if the change warrants documentation.\n");
            return;
        }
        sb.append("Current content of the in-scope documentation files:\n\n");
        int totalChars = 0;
        int included = 0;
        for (String rel : docs) {
            if (included >= MAX_DOC_FILES_IN_CONTEXT || totalChars > MAX_DOC_CONTEXT_CHARS) {
                sb.append("\n(Remaining in-scope documentation omitted due to size limits.)\n");
                break;
            }
            try {
                String content = Files.readString(workspace.resolve(rel), StandardCharsets.UTF_8);
                if (content.length() > MAX_SINGLE_DOC_CHARS) {
                    content = content.substring(0, MAX_SINGLE_DOC_CHARS) + "\n...(file truncated)";
                }
                sb.append("--- File: ").append(rel).append(" ---\n");
                sb.append(content).append("\n\n");
                totalChars += content.length();
                included++;
            } catch (IOException e) {
                log.debug("Could not read in-scope doc {}: {}", rel, e.getMessage());
            }
        }
    }

    /**
     * Walks the checkout and returns the workspace-relative paths of every
     * existing file that is in the configured documentation scope (Markdown +
     * matches an include pattern), skipping the {@code .git} directory.
     */
    List<String> findInScopeDocs(Path workspace, GlobSet includeGlobs) {
        List<String> result = new ArrayList<>();
        if (workspace == null) {
            return result;
        }
        Path root = workspace.toAbsolutePath().normalize();
        try (Stream<Path> paths = Files.walk(root)) {
            paths.filter(Files::isRegularFile)
                    .forEach(p -> {
                        String rel = root.relativize(p.toAbsolutePath().normalize())
                                .toString().replace('\\', '/');
                        if (rel.startsWith(".git/") || rel.equals(".git")) {
                            return;
                        }
                        if (DocPathGuard.isAllowedDocPath(includeGlobs, rel)) {
                            result.add(rel);
                        }
                    });
        } catch (IOException e) {
            log.warn("Could not scan workspace for in-scope docs: {}", e.getMessage());
        }
        result.sort(String::compareTo);
        return result;
    }

    private void postComment(String owner, String repo, long prNumber, String body) {
        try {
            repositoryClient.postPullRequestComment(owner, repo, prNumber, body);
        } catch (RuntimeException e) {
            log.warn("Failed to post readme-sync comment on PR #{}: {}", prNumber, e.getMessage());
        }
    }

    private void postReviewComment(String owner, String repo, long prNumber, String body) {
        try {
            repositoryClient.postReviewComment(owner, repo, prNumber, body);
        } catch (RuntimeException e) {
            log.warn("Failed to post readme-sync review comment on PR #{}: {}", prNumber, e.getMessage());
        }
    }
}
