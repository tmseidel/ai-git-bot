package org.remus.giteabot.agent.validation;

import org.remus.giteabot.agent.validation.model.CommandResult;
import org.remus.giteabot.repository.model.RepositoryUser;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The Git operations a workflow needs to merge a pull request's base branch into its head inside a
 * {@link Workspace}: history for the merge base, the merge itself without committing, the conflict
 * state of the index, and the checks that tell what changed after the conflicts were edited.
 *
 * <p>Never rewrites history: the merge is committed through {@link Workspace#commitAndPush} as a
 * merge commit and pushed without force. Local commands run in the checkout; only
 * {@link #fetchHistory} and {@link #remoteBranchSha} reach the remote.</p>
 */
public class WorkspaceMerge {

    private static final int LOCAL_TIMEOUT_SECONDS = 60;
    private static final int REMOTE_TIMEOUT_SECONDS = 120;

    /** Index stage of the checked-out side (the pull request head) during a merge. */
    public static final int STAGE_HEAD = 2;
    /** Index stage of the merged-in side (the base branch) during a merge. */
    public static final int STAGE_BASE = 3;

    private final Workspace workspace;
    private final int historyTimeoutSeconds;

    /**
     * @param historyTimeoutSeconds time budget of the history fetch, which can download the whole
     *                              repository (use the clone budget)
     */
    public WorkspaceMerge(Workspace workspace, int historyTimeoutSeconds) {
        this.workspace = workspace;
        this.historyTimeoutSeconds = Math.max(REMOTE_TIMEOUT_SECONDS, historyTimeoutSeconds);
    }

    /** The remote-tracking ref {@link #fetchHistory} stores the base branch under. */
    public static String baseRef(String baseBranch) {
        return "refs/remotes/origin/" + baseBranch;
    }

    /**
     * Gives the checkout the history a merge needs: converts a shallow clone into a complete one
     * once, then fetches the base branch (complete as well) into {@link #baseRef}.
     */
    public CommandResult fetchHistory(String baseBranch) {
        CommandResult shallow = workspace.git(LOCAL_TIMEOUT_SECONDS, "rev-parse", "--is-shallow-repository");
        if (shallow.success() && lastLine(shallow.output()).equals("true")) {
            CommandResult unshallow = workspace.gitRemote(historyTimeoutSeconds, "fetch", "--unshallow", "origin");
            if (!unshallow.success()) {
                return unshallow;
            }
        }
        return workspace.gitRemote(historyTimeoutSeconds, "fetch", "origin",
                "+refs/heads/" + baseBranch + ":" + baseRef(baseBranch));
    }

    /** The commit the checkout is on, or {@code null} when Git cannot tell. */
    public String headSha() {
        CommandResult result = workspace.git(LOCAL_TIMEOUT_SECONDS, "rev-parse", "HEAD");
        return result.success() ? lastLine(result.output()) : null;
    }

    /** Whether {@code ref} is already contained in the checked-out commit's history. */
    public boolean headContains(String ref) {
        return workspace.git(LOCAL_TIMEOUT_SECONDS, "merge-base", "--is-ancestor", ref, "HEAD").success();
    }

    /** The merge base of the checked-out commit and {@code ref}, or {@code null} when there is none. */
    public String mergeBase(String ref) {
        CommandResult result = workspace.git(LOCAL_TIMEOUT_SECONDS, "merge-base", "HEAD", ref);
        return result.success() ? lastLine(result.output()) : null;
    }

    /**
     * Merges {@code ref} into the checkout without committing ({@code --no-commit --no-ff}), with
     * {@code diff3} conflict markers so a conflicted file also shows the merge base's version. A
     * merge stopped by conflicts is not a failure of this call: read {@link #unmergedPaths()}.
     *
     * @return {@code success == false} only when Git refused or failed to merge for another reason
     *         (unrelated histories, a dirty checkout, ...)
     */
    public CommandResult merge(String ref) {
        CommandResult result = GitCommandRunner.run(workspace.path().toFile(),
                new String[]{"git", "-c", "merge.conflictStyle=diff3", "merge", "--no-commit", "--no-ff",
                        "--no-edit", ref},
                LOCAL_TIMEOUT_SECONDS, identityEnvironment());
        if (result.success() || !unmergedPaths().isEmpty()) {
            return new CommandResult(true, result.output());
        }
        return result;
    }

    /** The paths the index still holds in more than one stage (unresolved conflicts), sorted. */
    public List<String> unmergedPaths() {
        CommandResult result = workspace.git(LOCAL_TIMEOUT_SECONDS, "diff", "--name-only", "--diff-filter=U", "-z");
        return result.success() ? sortedNulSeparated(result.output()) : List.of();
    }

    /** Whether the index holds {@code path} in the given stage ({@link #STAGE_HEAD}/{@link #STAGE_BASE}). */
    public boolean hasStage(String path, int stage) {
        return workspace.git(LOCAL_TIMEOUT_SECONDS, "cat-file", "-e", ":" + stage + ":" + path).success();
    }

    /**
     * One line per commit in {@code range} that touches one of {@code paths}, newest first, at most
     * {@code max} lines: short hash, author date and subject.
     */
    public String log(String range, List<String> paths, int max) {
        List<String> args = new ArrayList<>(List.of("log", "--no-merges", "--max-count=" + max,
                "--date=short", "--format=%h %ad %s", range, "--"));
        args.addAll(paths);
        CommandResult result = workspace.git(LOCAL_TIMEOUT_SECONDS, args.toArray(String[]::new));
        return result.success() ? result.output().strip() : "";
    }

    /**
     * Whether the checkout is still in the middle of the merge ({@code MERGE_HEAD} exists) on
     * {@code branch} — i.e. nobody switched branches or aborted the merge since {@link #merge}.
     */
    public boolean mergeInProgressOn(String branch) {
        CommandResult mergeHead = workspace.git(LOCAL_TIMEOUT_SECONDS, "rev-parse", "-q", "--verify", "MERGE_HEAD");
        return mergeHead.success() && branch != null && branch.equals(currentBranch());
    }

    /** The branch the checkout is on, or {@code null} on a detached head or when Git cannot tell. */
    public String currentBranch() {
        CommandResult current = workspace.git(LOCAL_TIMEOUT_SECONDS, "symbolic-ref", "--short", "-q", "HEAD");
        return current.success() ? lastLine(current.output()) : null;
    }

    /** Stages the working-tree state of {@code paths}, deletions included ({@code git add -A}). */
    public CommandResult stage(List<String> paths) {
        List<String> args = new ArrayList<>(List.of("add", "-A", "--"));
        args.addAll(paths);
        return workspace.git(LOCAL_TIMEOUT_SECONDS, args.toArray(String[]::new));
    }

    /** The commit {@code branch} points to on the remote right now, or {@code null} when it does not exist. */
    public String remoteBranchSha(String branch) {
        CommandResult result = workspace.gitRemote(REMOTE_TIMEOUT_SECONDS, "ls-remote", "origin",
                "refs/heads/" + branch);
        if (!result.success()) {
            return null;
        }
        String wanted = "refs/heads/" + branch;
        return result.output().lines()
                .map(line -> line.split("\\s+"))
                .filter(parts -> parts.length == 2 && parts[1].equals(wanted))
                .map(parts -> parts[0])
                .findFirst().orElse(null);
    }

    private Map<String, String> identityEnvironment() {
        RepositoryUser user = workspace.repositoryUser();
        if (user == null) {
            return Map.of();
        }
        return Map.of("GIT_AUTHOR_NAME", user.displayName(), "GIT_AUTHOR_EMAIL", user.email(),
                "GIT_COMMITTER_NAME", user.displayName(), "GIT_COMMITTER_EMAIL", user.email());
    }

    private static List<String> sortedNulSeparated(String output) {
        if (output == null || output.isEmpty()) {
            return List.of();
        }
        return Stream.of(output.split("\0"))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .map(s -> s.replace('\\', '/'))
                .distinct().sorted().toList();
    }

    private static String lastLine(String output) {
        if (output == null) {
            return "";
        }
        List<String> lines = Arrays.stream(output.split("\\R")).map(String::strip)
                .filter(s -> !s.isEmpty()).toList();
        return lines.isEmpty() ? "" : lines.getLast();
    }
}
