package org.remus.giteabot.agent.validation;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.validation.model.CommandResult;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * Read access to other revisions of the repository checked out in a {@link Workspace}: makes an
 * earlier commit of the pull request available in a shallow checkout and diffs the checked-out
 * head against it. Never changes the checkout or the remote.
 */
@Slf4j
public class WorkspaceRevisions {

    /**
     * Largest diff {@link #diffSince} returns. A larger one is not cut but refused, since a cut
     * diff silently loses changed files.
     */
    static final int MAX_DIFF_BYTES = 32 * 1024 * 1024;

    private static final int LOCAL_TIMEOUT_SECONDS = 60;
    private static final int REMOTE_TIMEOUT_SECONDS = 120;
    private static final Pattern SHA = Pattern.compile("[0-9a-fA-F]{7,64}");

    private final Workspace workspace;
    private final int fetchTimeoutSeconds;
    private final int maxDiffBytes;

    /**
     * @param fetchTimeoutSeconds time budget of a history fetch, which can download the whole
     *                            repository (use the clone budget)
     */
    public WorkspaceRevisions(Workspace workspace, int fetchTimeoutSeconds) {
        this(workspace, fetchTimeoutSeconds, MAX_DIFF_BYTES);
    }

    WorkspaceRevisions(Workspace workspace, int fetchTimeoutSeconds, int maxDiffBytes) {
        this.workspace = workspace;
        this.fetchTimeoutSeconds = Math.max(REMOTE_TIMEOUT_SECONDS, fetchTimeoutSeconds);
        this.maxDiffBytes = maxDiffBytes;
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
     * The complete unified diff from {@code sha} to the checked-out head with {@code contextLines}
     * lines of context, renames detected. {@code null} when Git cannot produce it or it is larger
     * than {@link #MAX_DIFF_BYTES} — never a cut diff.
     *
     * <p>Git writes the diff to a file next to the checkout: the captured output of a Git
     * command is capped (and shared with Git's warnings), so it would silently drop the files past
     * the cap.</p>
     */
    public String diffSince(String sha, int contextLines) {
        if (sha == null || !SHA.matcher(sha).matches() || workspace.root() == null) {
            return null;
        }
        Path diffFile = workspace.root().resolve("since-" + sha + "-U" + Math.max(0, contextLines) + ".diff");
        try {
            CommandResult diff = workspace.git(LOCAL_TIMEOUT_SECONDS, "-c", "core.quotePath=false", "diff",
                    "--no-color", "--no-ext-diff", "--no-textconv", "-M", "-U" + Math.max(0, contextLines),
                    "--output=" + diffFile.toAbsolutePath(), "--end-of-options", sha, "HEAD", "--");
            if (!diff.success()) {
                log.warn("git diff {}..HEAD failed: {}", sha, diff.output());
                return null;
            }
            byte[] bytes;
            try (InputStream in = Files.newInputStream(diffFile)) {
                bytes = in.readNBytes(maxDiffBytes + 1);
            }
            if (bytes.length > maxDiffBytes) {
                log.warn("The diff {}..HEAD exceeds {} bytes", sha, maxDiffBytes);
                return null;
            }
            // Invalid UTF-8 (e.g. Latin-1 files) becomes U+FFFD; the line structure is kept.
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.warn("Could not read the diff {}..HEAD: {}", sha, e.getMessage());
            return null;
        } finally {
            try {
                Files.deleteIfExists(diffFile);
            } catch (IOException e) {
                log.debug("Could not delete {}: {}", diffFile, e.getMessage());
            }
        }
    }

    private boolean hasCommit(String sha) {
        return workspace.git(LOCAL_TIMEOUT_SECONDS, "cat-file", "-e", sha + "^{commit}").success();
    }
}
