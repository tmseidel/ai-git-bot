package org.remus.giteabot.agent.validation;

import org.remus.giteabot.agent.validation.model.CommandResult;

import java.util.regex.Pattern;

/**
 * Read access to other revisions of the repository checked out in a {@link Workspace}: makes an
 * earlier commit of the pull request available in a shallow checkout and diffs the checked-out
 * head against it. Never changes the checkout or the remote.
 */
public class WorkspaceRevisions {

    private static final int LOCAL_TIMEOUT_SECONDS = 60;
    private static final int REMOTE_TIMEOUT_SECONDS = 120;
    private static final Pattern SHA = Pattern.compile("[0-9a-fA-F]{7,64}");

    private final Workspace workspace;
    private final int fetchTimeoutSeconds;

    /**
     * @param fetchTimeoutSeconds time budget of a history fetch, which can download the whole
     *                            repository (use the clone budget)
     */
    public WorkspaceRevisions(Workspace workspace, int fetchTimeoutSeconds) {
        this.workspace = workspace;
        this.fetchTimeoutSeconds = Math.max(REMOTE_TIMEOUT_SECONDS, fetchTimeoutSeconds);
    }

    /**
     * Whether commit {@code sha} is available in the checkout, fetching it when it is not: first the
     * commit alone (providers that serve any reachable commit), then the complete history of the
     * checkout. {@code false} when the commit no longer exists on the remote, e.g. after a force push.
     */
    public boolean ensureCommit(String sha) {
        if (sha == null || !SHA.matcher(sha).matches()) {
            return false;
        }
        if (hasCommit(sha)) {
            return true;
        }
        workspace.gitRemote(fetchTimeoutSeconds, "fetch", "--no-tags", "--depth=1", "origin", sha);
        if (hasCommit(sha)) {
            return true;
        }
        CommandResult shallow = workspace.git(LOCAL_TIMEOUT_SECONDS, "rev-parse", "--is-shallow-repository");
        if (shallow.success() && shallow.output() != null && shallow.output().strip().endsWith("true")) {
            workspace.gitRemote(fetchTimeoutSeconds, "fetch", "--no-tags", "--unshallow", "origin");
        }
        return hasCommit(sha);
    }

    /**
     * The unified diff from {@code sha} to the checked-out head with {@code contextLines} lines of
     * context, renames detected, or {@code null} when Git cannot produce it.
     */
    public String diffSince(String sha, int contextLines) {
        if (sha == null || !SHA.matcher(sha).matches()) {
            return null;
        }
        CommandResult diff = workspace.git(LOCAL_TIMEOUT_SECONDS, "diff", "--no-color", "--no-ext-diff",
                "--no-textconv", "-M", "-U" + Math.max(0, contextLines), sha, "HEAD", "--");
        return diff.success() ? diff.output() : null;
    }

    private boolean hasCommit(String sha) {
        return workspace.git(LOCAL_TIMEOUT_SECONDS, "cat-file", "-e", sha + "^{commit}").success();
    }
}
