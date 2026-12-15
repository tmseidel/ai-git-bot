package org.remus.giteabot.prworkflow.unittest;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.agent.validation.model.PullRequestWorkspaceMode;
import org.remus.giteabot.agent.validation.model.WorkspaceResult;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.event.model.WebhookPayload;
import org.remus.giteabot.prworkflow.PrPayloadHydrator;
import org.remus.giteabot.prworkflow.WorkflowCancelledException;
import org.remus.giteabot.prworkflow.WorkflowToolSurface;
import org.remus.giteabot.prworkflow.WorkflowToolSurfaceFactory;
import org.remus.giteabot.prworkflow.e2e.model.SuiteLifecycleMode;
import org.remus.giteabot.prworkflow.model.PrWorkflowContext;
import org.remus.giteabot.prworkflow.unittest.agents.UnitTestAuthorAgent;
import org.remus.giteabot.prworkflow.unittest.coverage.CoverageResult;
import org.remus.giteabot.prworkflow.unittest.entity.UnitTestCase;
import org.remus.giteabot.prworkflow.unittest.entity.UnitTestSuite;
import org.remus.giteabot.prworkflow.unittest.model.UnitTestFramework;
import org.remus.giteabot.prworkflow.unittest.runner.UnitTestOutcome;
import org.remus.giteabot.prworkflow.unittest.runner.UnitTestRunRequest;
import org.remus.giteabot.prworkflow.unittest.runner.UnitTestRunner;
import org.remus.giteabot.prworkflow.unittest.tools.UnitTestToolContext;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.systemsettings.entity.SystemPrompt;

import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Core business logic of the unit-test-author workflow. Not a Spring singleton
 * — instances are created per-bot by {@link UnitTestServiceFactory} with the
 * bot's own {@link AiClient} and {@link RepositoryApiClient}, mirroring
 * {@code AgentReviewService}.
 *
 * <p>The flow is: clone the PR head branch, hand the diff + changed production
 * files to the {@link UnitTestAuthorAgent} (which writes test files into the
 * checkout and persists {@link UnitTestCase} rows), optionally commit the new
 * tests onto the PR branch, run the project's own test runner for a report, and
 * post a single Markdown summary comment.</p>
 *
 * <p>The comments are posted in the bot's response language; the runner's own outcome summary
 * stays English (it is also the run summary).</p>
 */
@Slf4j
public class UnitTestService {

    static final int MAX_DIFF_CHARS_FOR_CONTEXT = 60_000;
    static final int MAX_FILE_CONTEXT_CHARS = 80_000;
    static final int MAX_CHANGED_FILES_IN_CONTEXT = 25;

    private final RepositoryPlatform repositoryPlatform;
    private final RepositoryApiClient repositoryClient;
    private final AiClient aiClient;
    private final SystemPrompt systemPrompt;

    private final WorkspaceService workspaceService;
    private final FrameworkDetector frameworkDetector;
    private final UnitTestAuthorAgent authorAgent;
    private final UnitTestRunner runner;
    private final UnitTestSuiteRepository suiteRepository;
    /** Builds the run's tool surface (own tools + the bot's selected read-only catalogue tools). */
    private final WorkflowToolSurfaceFactory surfaceFactory;

    public UnitTestService(RepositoryPlatform repositoryPlatform,
                           AiClient aiClient,
                           SystemPrompt systemPrompt,
                           WorkspaceService workspaceService,
                           FrameworkDetector frameworkDetector,
                           UnitTestAuthorAgent authorAgent,
                           UnitTestRunner runner,
                           UnitTestSuiteRepository suiteRepository,
                           WorkflowToolSurfaceFactory surfaceFactory) {
        this.repositoryPlatform = repositoryPlatform;
        this.repositoryClient = repositoryPlatform.getClient();
        this.aiClient = aiClient;
        this.systemPrompt = systemPrompt;
        this.workspaceService = workspaceService;
        this.frameworkDetector = frameworkDetector;
        this.authorAgent = authorAgent;
        this.runner = runner;
        this.suiteRepository = suiteRepository;
        this.surfaceFactory = surfaceFactory;
    }

    /** Inputs resolved from the workflow params by {@link UnitTestWorkflow}. */
    public record Request(PrWorkflowContext context,
                          UnitTestFramework configuredFramework,
                          int maxRetries,
                          int maxTestCases,
                          SuiteLifecycleMode lifecycleMode) {
    }

    /** Terminal result the workflow maps onto a {@code WorkflowResult}. */
    public record Result(Status status, String summary) {
        public enum Status { SUCCESS, FAILED, SKIPPED }

        public static Result success(String s) { return new Result(Status.SUCCESS, s); }
        public static Result failed(String s)  { return new Result(Status.FAILED, s); }
        public static Result skipped(String s) { return new Result(Status.SKIPPED, s); }
    }

    public Result generate(Request request) {
        PrWorkflowContext context = request.context();
        WebhookPayload payload = context.payload();
        String owner = payload.getRepository().getOwner().getLogin();
        String repo = payload.getRepository().getName();
        long prNumber = PrPayloadHydrator.resolvePrNumberOrZero(payload);
        String language = language(context);

        String diff = repositoryClient.getPullRequestDiff(owner, repo, prNumber);
        if (diff == null || diff.isBlank()) {
            postComment(owner, repo, prNumber, UnitTestSummaryRenderer.renderSkipped(prNumber,
                    BotLanguages.text(language, "prWorkflow.common.noDiff"), language));
            return Result.skipped("No diff");
        }

        String headBranch = PrPayloadHydrator.resolveHeadBranch(repositoryClient, payload, owner, repo, prNumber);
        if (headBranch == null) {
            // Never fall back to the default branch: this workflow clones the head
            // branch and (in commit-to-pr mode) pushes generated tests to it.
            // Cloning/committing the wrong branch would push tests to the default
            // branch. Skip instead.
            log.warn("unit-test: could not resolve PR head branch for PR #{} in {}/{} — skipping",
                    prNumber, owner, repo);
            postComment(owner, repo, prNumber, UnitTestSummaryRenderer.renderSkipped(prNumber,
                    BotLanguages.text(language, "prWorkflow.unitTest.unresolvedHead"), language));
            return Result.skipped("Unresolved PR head branch");
        }

        try {
            context.requireActive("before preparing unit-test workspace");
            WorkspaceResult ws = request.lifecycleMode() == SuiteLifecycleMode.COMMIT_TO_PR
                    ? workspaceService.preparePullRequestWorkspace(
                            repositoryPlatform, owner, repo, headBranch, prNumber,
                            PullRequestWorkspaceMode.PUSH_BACK)
                    : workspaceService.prepareWorkspace(
                            repositoryPlatform, owner, repo, headBranch, prNumber);
            if (!ws.success()) {
                postComment(owner, repo, prNumber,
                        UnitTestSummaryRenderer.renderFailed(prNumber, BotLanguages.text(language,
                                "prWorkflow.common.workspaceFailed", String.valueOf(ws.error())), language));
                return Result.failed("Workspace preparation failed");
            }
            try (Workspace workspace = ws.workspace()) {
                return generateInWorkspace(workspace, request, owner, repo, prNumber, headBranch, diff);
            }
        } catch (WorkflowCancelledException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("Unit-test workflow failed for PR #{} in {}/{}: {}",
                    prNumber, owner, repo, e.getMessage(), e);
            postComment(owner, repo, prNumber,
                    UnitTestSummaryRenderer.renderFailed(prNumber, BotLanguages.text(language,
                            "prWorkflow.common.unexpectedError", String.valueOf(e.getMessage())), language));
            return Result.failed(e.getMessage());
        }
    }

    /** Authors the tests in the prepared workspace, commits them if requested, and runs them. */
    private Result generateInWorkspace(Workspace workspace, Request request, String owner, String repo,
                                       long prNumber, String headBranch, String diff) {
        PrWorkflowContext context = request.context();
        WebhookPayload payload = context.payload();
        String prTitle = payload.getPullRequest() == null ? null : payload.getPullRequest().getTitle();
        String prBody = payload.getPullRequest() == null ? null : payload.getPullRequest().getBody();
        String headRef = headSha(payload) != null ? headSha(payload) : headBranch;
        String language = language(context);

        UnitTestFramework framework = resolveFramework(request, workspace.path());
        if (framework == null) {
            postComment(owner, repo, prNumber,
                    UnitTestSummaryRenderer.renderSkipped(prNumber, BotLanguages.text(language,
                            "prWorkflow.unitTest.noToolchain",
                            "maven, gradle, npm, pytest, go, cargo, dotnet, bundle, make, gcc, g++"), language));
            return Result.skipped("No framework detected");
        }

        postComment(owner, repo, prNumber,
                UnitTestSummaryRenderer.renderStarting(prNumber, framework, language));
        context.appendStep("unit-test-start",
                "Generating unit tests (framework=" + framework.key() + ")");

        // Persist the suite first so the writer tool can attach cases to it.
        context.requireActive("before persisting unit-test suite");
        UnitTestSuite suite = new UnitTestSuite();
        suite.setRunId(context.runId());
        suite.setPrNumber(prNumber);
        suite.setFramework(framework);
        suite.setSourceTreeRef(headSha(payload));
        suite.setLifecycleMode(request.lifecycleMode());
        suite.setCreatedAt(Instant.now());
        suite = suiteRepository.save(suite);

        String kickoff = buildKickoffMessage(owner, repo, headRef, framework, prTitle, prBody, diff,
                request.maxTestCases());
        UnitTestToolContext toolContext = new UnitTestToolContext(suite, workspace.path(), framework,
                request.maxTestCases());
        WorkflowToolSurface surface = surfaceFactory.create(context.bot(), repositoryClient,
                UnitTestAuthorAgent.WORKFLOW_TOOLS, owner, repo, prNumber, workspace);

        context.requireActive("before running unit-test author agent");
        UnitTestAuthorAgent.Result authored = authorAgent.write(
                aiClient, surface, toolContext, kickoff, systemPrompt);

        if (!authored.wroteAnything()) {
            postComment(owner, repo, prNumber,
                    UnitTestSummaryRenderer.renderFailed(prNumber,
                            BotLanguages.text(language, "prWorkflow.unitTest.noFiles"), language));
            context.appendStep("unit-test-author", "No files written");
            return Result.failed("No tests generated");
        }
        context.appendStep("unit-test-author", "Wrote " + authored.filesWritten() + " test file(s)");

        // Commit the freshly written tests onto the PR branch *before* running
        // them: at this point the working tree only contains the new test
        // files, so the commit stays clean (no build artefacts).
        boolean committed = false;
        boolean commitFailed = false;
        if (request.lifecycleMode() == SuiteLifecycleMode.COMMIT_TO_PR) {
            if (!workspace.hasUncommittedChanges()) {
                context.appendStep("unit-test-commit", "Commit failed — no workspace changes found");
                commitFailed = true;
            } else {
                context.requireActive("before committing generated unit tests");
                // Pre-commit guard (defence-in-depth behind the write-time guard):
                // re-verify every changed file is an allowed test location for the
                // framework. If anything outside a test location was touched we
                // must not push it — the workflow's "production code is never
                // touched" guarantee takes precedence over committing the tests.
                List<String> offending = workspace.listChangedFiles().stream()
                        .filter(p -> !UnitTestPathGuard.isAllowedTestPath(framework, p))
                        .toList();
                if (!offending.isEmpty()) {
                    log.warn("Aborting unit-test commit for PR #{}: changed files outside allowed "
                            + "test locations for {}: {}", prNumber, framework.key(), offending);
                    context.appendStep("unit-test-commit",
                            "Commit aborted — non-test files changed: " + offending);
                    commitFailed = true;
                } else {
                    committed = workspace.commitAndPush(headBranch,
                            "test: add AI-generated unit tests for PR #" + prNumber, false);
                    context.appendStep("unit-test-commit",
                            committed ? "Committed generated tests to " + headBranch
                                    : "Commit skipped / failed");
                    commitFailed = !committed;
                }
            }
        }

        // Run the project's own test runner for the report (after committing,
        // so build artefacts never pollute the commit).
        UnitTestOutcome outcome = runTests(suite, workspace, framework, request.maxRetries());
        context.appendStep("unit-test-run", outcome.status() + " — " + outcome.summary());

        UnitTestSuite withCases = suiteRepository.findByIdWithCases(suite.getId()).orElse(suite);
        String comment = UnitTestSummaryRenderer.render(withCases, outcome, CoverageResult.unknown(), language);
        postReviewComment(owner, repo, prNumber, comment);

        if (commitFailed) {
            return Result.failed("Generated tests could not be committed to the PR branch");
        }

        return switch (outcome.status()) {
            case PASSED -> Result.success(
                    authored.filesWritten() + " test(s) generated and passing"
                            + (committed ? ", committed to PR" : ""));
            case FAILED -> Result.success(
                    authored.filesWritten() + " test(s) generated; " + outcome.failed()
                            + " failing — review required");
            case SKIPPED -> Result.skipped(outcome.summary());
            case ERROR -> Result.failed(outcome.summary());
        };
    }

    private UnitTestOutcome runTests(UnitTestSuite suite, Workspace workspace,
                                     UnitTestFramework framework, int maxRetries) {
        try {
            return runner.run(new UnitTestRunRequest(suite, workspace, framework, maxRetries, null));
        } catch (RuntimeException e) {
            log.warn("Unit-test runner threw for framework {}: {}", framework.key(), e.getMessage(), e);
            return UnitTestOutcome.error("Runner threw " + e.getClass().getSimpleName()
                    + ": " + e.getMessage());
        }
    }

    private UnitTestFramework resolveFramework(Request request, Path workspace) {
        if (request.configuredFramework() != null) {
            return request.configuredFramework();
        }
        return frameworkDetector.detect(workspace).orElse(null);
    }

    String buildKickoffMessage(String owner, String repo, String ref, UnitTestFramework framework,
                               String prTitle, String prBody, String diff, int maxTestFiles) {
        String truncatedDiff = diff.length() > MAX_DIFF_CHARS_FOR_CONTEXT
                ? diff.substring(0, MAX_DIFF_CHARS_FOR_CONTEXT) + "\n...(diff truncated)"
                : diff;
        StringBuilder sb = new StringBuilder(4096);
        sb.append("Write focused unit tests for the following pull request.\n\n");
        sb.append("Toolchain: ").append(framework.key()).append('\n');
        sb.append("Title: ").append(prTitle == null ? "(none)" : prTitle).append('\n');
        if (prBody != null && !prBody.isBlank()) {
            sb.append("Description:\n").append(prBody).append('\n');
        }
        sb.append("\nUnified diff:\n```diff\n").append(truncatedDiff).append("\n```\n\n");

        appendChangedFiles(sb, owner, repo, ref, diff);

        sb.append("\nWrite the tests now by calling `unit-test-write` once per test file, at most ")
                .append(maxTestFiles).append(" test file(s); further new files are refused. ")
                .append("When finished, reply with `DONE`.");
        return sb.toString();
    }

    private void appendChangedFiles(StringBuilder sb, String owner, String repo, String ref, String diff) {
        Set<String> changed = parseChangedFiles(diff);
        if (changed.isEmpty()) {
            return;
        }
        sb.append("Full content of the changed production files (at the PR head):\n\n");
        int totalChars = 0;
        int included = 0;
        for (String path : changed) {
            if (included >= MAX_CHANGED_FILES_IN_CONTEXT || totalChars > MAX_FILE_CONTEXT_CHARS) {
                sb.append("\n(Remaining changed files omitted due to size limits.)\n");
                break;
            }
            try {
                String content = repositoryClient.getFileContent(owner, repo, path, ref);
                if (content != null && !content.isEmpty()) {
                    sb.append("--- File: ").append(path).append(" ---\n");
                    sb.append(content).append("\n\n");
                    totalChars += content.length();
                    included++;
                }
            } catch (RuntimeException e) {
                log.debug("Could not fetch changed file {}: {}", path, e.getMessage());
            }
        }
    }

    /**
     * Extracts the post-image file paths from a unified diff ({@code +++ b/<path>}
     * lines), skipping deletions ({@code /dev/null}). Preserves diff order.
     */
    static Set<String> parseChangedFiles(String diff) {
        Set<String> files = new LinkedHashSet<>();
        if (diff == null) {
            return files;
        }
        for (String line : diff.split("\n")) {
            if (line.startsWith("+++ ")) {
                String path = line.substring(4).trim();
                if (path.equals("/dev/null")) {
                    continue;
                }
                if (path.startsWith("b/")) {
                    path = path.substring(2);
                }
                if (!path.isBlank()) {
                    files.add(path);
                }
            }
        }
        return files;
    }

    /** The bot's response language; {@code null} (English) when it is not set. */
    private static String language(PrWorkflowContext context) {
        return context.bot() == null ? null : context.bot().getLanguage();
    }

    private String headSha(WebhookPayload payload) {
        if (payload.getPullRequest() == null || payload.getPullRequest().getHead() == null) {
            return null;
        }
        return payload.getPullRequest().getHead().getSha();
    }

    private void postComment(String owner, String repo, long prNumber, String body) {
        try {
            repositoryClient.postPullRequestComment(owner, repo, prNumber, body);
        } catch (RuntimeException e) {
            log.warn("Failed to post unit-test comment on PR #{}: {}", prNumber, e.getMessage());
        }
    }

    private void postReviewComment(String owner, String repo, long prNumber, String body) {
        try {
            repositoryClient.postReviewComment(owner, repo, prNumber, body);
        } catch (RuntimeException e) {
            log.warn("Failed to post unit-test review comment on PR #{}: {}", prNumber, e.getMessage());
        }
    }
}




