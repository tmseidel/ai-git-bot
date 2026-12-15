package org.remus.giteabot.prworkflow.e2e.promotion;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.RepositoryPlatformFactory;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.WorkspaceService;
import org.remus.giteabot.agent.validation.model.PullRequestWorkspaceMode;
import org.remus.giteabot.agent.validation.model.WorkspaceResult;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.config.model.LocalizedText;
import org.remus.giteabot.prworkflow.PrWorkflowRunRepository;
import org.remus.giteabot.prworkflow.e2e.entity.PrTestCase;
import org.remus.giteabot.prworkflow.e2e.entity.PrTestSuite;
import org.remus.giteabot.prworkflow.e2e.model.SuiteLifecycleMode;
import org.remus.giteabot.prworkflow.entity.PrWorkflowRun;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * M7 — turns a generated {@link PrTestSuite} into a real change on the
 * source repository. Three modes are supported (see
 * {@link SuiteLifecycleMode}):
 *
 * <ul>
 *     <li>{@link SuiteLifecycleMode#OFFER_AS_PR OFFER_AS_PR} — clones the
 *         feature branch into a sandbox, writes every generated
 *         {@link PrTestCase} under {@code tests/e2e/pr-{n}/}, commits onto
 *         a fresh branch {@code ai-tests/pr-{n}-r{runId}}, pushes it and
 *         opens a follow-up PR <em>against the feature branch</em>. The
 *         original PR author reviews the proposed tests in isolation.</li>
 *     <li>{@link SuiteLifecycleMode#PROMOTE_ON_MERGE PROMOTE_ON_MERGE} —
 *         only triggered after the parent PR merges. Clones the
 *         repository's default branch, writes the tests under
 *         {@code tests/e2e/}, commits onto
 *         {@code ai-tests/promoted-pr-{n}-r{runId}}, pushes and opens a
 *         follow-up PR against the default branch. The tests become part
 *         of the standard CI matrix.</li>
 *     <li>{@link SuiteLifecycleMode#COMMIT_TO_PR COMMIT_TO_PR} — clones
 *         the feature branch, writes the tests under
 *         {@code tests/e2e/pr-{n}/} and commits directly back to the
 *         feature branch without opening a separate PR. Useful for solo
 *         repositories where every extra PR is friction.</li>
 * </ul>
 *
 * <p>Idempotency: when the {@link PrWorkflowRun#getFollowUpPrNumber()} on
 * the supplied run is already populated, every mode returns
 * {@link Outcome#alreadyPromoted}. {@link SuiteLifecycleMode#EPHEMERAL} is
 * a no-op.</p>
 *
 * <p>Conflict policy: if a destination file path already exists in the
 * target branch (e.g. {@code tests/e2e/login.spec.ts}), the bot appends a
 * numeric suffix ({@code login_2.spec.ts}, {@code login_3.spec.ts}, …) so
 * the promotion never overwrites existing tests. The chosen final paths
 * are listed in the follow-up PR description.</p>
 *
 * <p>Failures are surfaced as {@link Outcome#failure} — the caller is
 * expected to log and continue. The original workflow run is never
 * rolled back.</p>
 *
 * <p>The follow-up PR description is written in the bot's response language; its title and the
 * commit message stay English. Outcome messages keep their key, so the comment can show them in
 * the bot's language while logs and the run summary stay English.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SuitePromotionService {

    private final WorkspaceService workspaceService;
    private final RepositoryPlatformFactory repositoryPlatformFactory;
    private final PrWorkflowRunRepository runRepository;

    public Outcome promote(Bot bot, PrWorkflowRun run, PrTestSuite suite,
                           String repoOwner, String repoName, String featureBranch) {
        try {
            return promoteInternal(bot, run, suite, repoOwner, repoName, featureBranch);
        } catch (RuntimeException e) {
            log.error("M7 promotion failed unexpectedly for {}/{}", repoOwner, repoName, e);
            return Outcome.failure(LocalizedText.of("prWorkflow.promotion.unexpectedFailure",
                    String.valueOf(e.getMessage())));
        }
    }

    private Outcome promoteInternal(Bot bot, PrWorkflowRun run, PrTestSuite suite,
                                    String repoOwner, String repoName, String featureBranch) {
        if (suite == null || suite.getCases() == null || suite.getCases().isEmpty()) {
            return Outcome.skipped(LocalizedText.of("prWorkflow.promotion.noCases"));
        }
        SuiteLifecycleMode mode = suite.getLifecycleMode();
        if (mode == null || mode == SuiteLifecycleMode.EPHEMERAL) {
            return Outcome.skipped(LocalizedText.of("prWorkflow.promotion.noAction", String.valueOf(mode)));
        }
        if (run.getFollowUpPrNumber() != null) {
            return Outcome.alreadyPromoted(run.getFollowUpPrNumber());
        }

        RepositoryPlatform platform;
        try {
            platform = repositoryPlatformFactory.getPlatform(bot.getGitIntegration());
        } catch (RuntimeException e) {
            return Outcome.failure(LocalizedText.of("prWorkflow.promotion.clientFailed",
                    String.valueOf(e.getMessage())));
        }
        RepositoryApiClient client = platform.getClient();

        long prNumber = suite.getPrNumber();
        if (mode == SuiteLifecycleMode.OFFER_AS_PR
                && workspaceService.isAuthoritativePullRequestFromFork(
                        client, repoOwner, repoName, featureBranch, prNumber)) {
            return Outcome.failure(LocalizedText.of("prWorkflow.common.forkOfferNotSupported"));
        }
        String baseBranch = switch (mode) {
            case PROMOTE_ON_MERGE -> client.getDefaultBranch(repoOwner, repoName);
            case OFFER_AS_PR, COMMIT_TO_PR -> featureBranch;
            case EPHEMERAL -> throw new IllegalStateException("EPHEMERAL rejected above");
        };
        if (baseBranch == null || baseBranch.isBlank()) {
            return Outcome.failure(LocalizedText.of("prWorkflow.promotion.noBaseBranch", String.valueOf(mode)));
        }

        String targetDir = (mode == SuiteLifecycleMode.PROMOTE_ON_MERGE)
                ? "tests/e2e"
                : "tests/e2e/pr-" + prNumber;


        String uniqueSuffix = (run.getId() != null)
                ? ("r" + run.getId())
                : ("t" + System.currentTimeMillis());

        String workBranch = switch (mode) {
            case PROMOTE_ON_MERGE -> "ai-tests/promoted-pr-" + prNumber + "-" + uniqueSuffix;
            case OFFER_AS_PR      -> "ai-tests/pr-" + prNumber + "-" + uniqueSuffix;
            case COMMIT_TO_PR     -> baseBranch;
            case EPHEMERAL        -> throw new IllegalStateException("EPHEMERAL rejected above");
        };

        WorkspaceResult ws = mode == SuiteLifecycleMode.COMMIT_TO_PR
                ? workspaceService.preparePullRequestWorkspace(
                        platform, repoOwner, repoName, baseBranch, prNumber,
                        PullRequestWorkspaceMode.PUSH_BACK)
                : workspaceService.prepareWorkspace(
                        platform, repoOwner, repoName, baseBranch,
                        mode == SuiteLifecycleMode.PROMOTE_ON_MERGE ? null : prNumber);
        if (!ws.success()) {
            return Outcome.failure(LocalizedText.of("prWorkflow.promotion.workspaceFailed",
                    String.valueOf(ws.error())));
        }
        try (Workspace workspace = ws.workspace()) {
            final List<String> writtenPaths;
            try {
                writtenPaths = writeCases(workspace.path(), targetDir, suite.getCases());
            } catch (IOException e) {
                return Outcome.failure(LocalizedText.of("prWorkflow.promotion.writeFailed",
                        String.valueOf(e.getMessage())));
            }
            if (writtenPaths.isEmpty()) {
                return Outcome.failure(LocalizedText.of("prWorkflow.promotion.noFilesWritten"));
            }

            boolean pushed = workspace.commitAndPush(workBranch,
                    commitMessage(mode, prNumber),
                    mode != SuiteLifecycleMode.COMMIT_TO_PR);
            if (!pushed) {
                return Outcome.failure(LocalizedText.of("prWorkflow.promotion.pushFailed", workBranch));
            }

            if (mode == SuiteLifecycleMode.COMMIT_TO_PR) {
                run.setFollowUpPrNumber(prNumber); // mirror parent PR number for idempotency
                runRepository.save(run);
                return Outcome.committed(workBranch, writtenPaths);
            }

            String title = (mode == SuiteLifecycleMode.PROMOTE_ON_MERGE)
                    ? "Promote E2E tests from merged PR #" + prNumber
                    : "Add E2E tests for PR #" + prNumber;
            String body = renderPrBody(mode, prNumber, targetDir, writtenPaths,
                    bot == null ? null : bot.getLanguage());
            Long followUpPr;
            try {
                followUpPr = client.createPullRequest(repoOwner, repoName, title, body,
                        workBranch, baseBranch);
            } catch (RuntimeException e) {
                return Outcome.failure(LocalizedText.of("prWorkflow.promotion.createPrFailed",
                        String.valueOf(e.getMessage())));
            }
            if (followUpPr == null) {
                return Outcome.failure(LocalizedText.of("prWorkflow.promotion.createPrReturnedNull"));
            }

            run.setFollowUpPrNumber(followUpPr);
            runRepository.save(run);
            log.info("M7 promotion: opened follow-up PR #{} on {}/{} (mode={}, branch={})",
                    followUpPr, repoOwner, repoName, mode, workBranch);
            return Outcome.promoted(followUpPr, workBranch, writtenPaths);
        }
    }

    private List<String> writeCases(Path workspace, String targetDir,
                                    List<PrTestCase> cases) throws IOException {
        Path baseDir = workspace.resolve(targetDir);
        Files.createDirectories(baseDir);

        Set<String> used = new HashSet<>();
        List<String> written = new ArrayList<>();
        for (PrTestCase tc : cases) {
            String original = sanitisePath(tc.getPath());
            String chosen = resolveConflict(baseDir, original, used);
            used.add(chosen);
            Path destination = baseDir.resolve(chosen);
            Files.createDirectories(destination.getParent());
            Files.writeString(destination,
                    tc.getContent() == null ? "" : tc.getContent());
            written.add(targetDir + "/" + chosen);
        }
        return written;
    }

    /**
     * If {@code targetDir/name} already exists on disk (or in {@code already}
     * chosen by an earlier case in this run), append a numeric suffix
     * before the first dot of the file name. Examples:
     * {@code login.spec.ts} → {@code login_2.spec.ts} → {@code login_3.spec.ts}.
     */
    static String resolveConflict(Path baseDir, String relativePath, Set<String> already) {
        Path candidate = baseDir.resolve(relativePath);
        if (!Files.exists(candidate) && !already.contains(relativePath)) {
            return relativePath;
        }
        String dirPart;
        String fileName;
        int slash = relativePath.lastIndexOf('/');
        if (slash >= 0) {
            dirPart = relativePath.substring(0, slash + 1);
            fileName = relativePath.substring(slash + 1);
        } else {
            dirPart = "";
            fileName = relativePath;
        }
        int dot = fileName.indexOf('.');
        String stem = dot >= 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot >= 0 ? fileName.substring(dot) : "";
        for (int i = 2; i < 1000; i++) {
            String attempt = dirPart + stem + "_" + i + ext;
            Path attemptPath = baseDir.resolve(attempt);
            if (!Files.exists(attemptPath) && !already.contains(attempt)) {
                return attempt;
            }
        }
        // Pathological fallback — should never happen in practice.
        return dirPart + stem + "_" + System.currentTimeMillis() + ext;
    }

    private static String sanitisePath(String raw) {
        if (raw == null || raw.isBlank()) {
            return "test.spec.ts";
        }
        String trimmed = raw.replace('\\', '/').trim();
        while (trimmed.startsWith("/") || trimmed.startsWith("./")) {
            trimmed = trimmed.startsWith("./") ? trimmed.substring(2) : trimmed.substring(1);
        }
        // Strip leading workspace dirs the agent might have already prefixed.
        String[] leadingPrefixes = {"tests/e2e/", "tests/", "e2e/"};
        for (String p : leadingPrefixes) {
            if (trimmed.startsWith(p)) {
                trimmed = trimmed.substring(p.length());
            }
        }
        return trimmed.isBlank() ? "test.spec.ts" : trimmed;
    }

    private String commitMessage(SuiteLifecycleMode mode, long prNumber) {
        return switch (mode) {
            case PROMOTE_ON_MERGE -> "test(e2e): promote generated tests from merged PR #" + prNumber;
            case OFFER_AS_PR      -> "test(e2e): generated tests for PR #" + prNumber;
            case COMMIT_TO_PR     -> "test(e2e): add generated tests for PR #" + prNumber;
            case EPHEMERAL        -> throw new IllegalStateException("EPHEMERAL never reaches commitMessage");
        };
    }

    private String renderPrBody(SuiteLifecycleMode mode, long prNumber,
                                String targetDir, List<String> paths, String language) {
        StringBuilder sb = new StringBuilder();
        sb.append(" **AI-Git-Bot** — ")
                .append(BotLanguages.text(language, "prWorkflow.promotion.prBodyIntro", "`" + mode.key() + "`"))
                .append("\n\n");
        String parent = "**#" + prNumber + "**";
        sb.append(BotLanguages.text(language, mode == SuiteLifecycleMode.PROMOTE_ON_MERGE
                ? "prWorkflow.promotion.prBodyMerged" : "prWorkflow.promotion.prBodyOffered", parent))
                .append("\n\n");
        sb.append("**").append(BotLanguages.text(language, "prWorkflow.promotion.prBodyFiles",
                "`" + targetDir + "/`")).append(":**\n\n");
        for (String p : paths) {
            sb.append("- `").append(p).append("`\n");
        }
        sb.append("\n---\n");
        sb.append("> ").append(BotLanguages.text(language, "prWorkflow.promotion.prBodyReview")).append('\n');
        return sb.toString();
    }

    /**
     * Outcome of a single {@link #promote} invocation. The caller logs the
     * outcome and posts an appropriate PR comment on the parent PR;
     * promotion never throws.
     */
    public record Outcome(Kind kind, Long followUpPrNumber, String branch,
                          List<String> writtenPaths, LocalizedText reason) {

        public enum Kind { PROMOTED, COMMITTED, ALREADY_PROMOTED, SKIPPED, FAILED }

        /** The English message, for logs and the run summary; {@code null} when there is none. */
        public String message() {
            return reason == null ? null : reason.english();
        }

        /** The message in the bot's response language (English when {@code null}). */
        public String message(String language) {
            return reason == null ? null : reason.in(language);
        }

        public static Outcome promoted(long prNumber, String branch, List<String> paths) {
            return new Outcome(Kind.PROMOTED, prNumber, branch, List.copyOf(paths), null);
        }

        public static Outcome committed(String branch, List<String> paths) {
            return new Outcome(Kind.COMMITTED, null, branch, List.copyOf(paths), null);
        }

        public static Outcome alreadyPromoted(long prNumber) {
            return new Outcome(Kind.ALREADY_PROMOTED, prNumber, null, List.of(),
                    LocalizedText.of("prWorkflow.promotion.alreadyExists", String.valueOf(prNumber)));
        }

        public static Outcome skipped(LocalizedText reason) {
            return new Outcome(Kind.SKIPPED, null, null, List.of(), reason);
        }

        public static Outcome failure(LocalizedText reason) {
            return new Outcome(Kind.FAILED, null, null, List.of(), reason);
        }

    }
}
