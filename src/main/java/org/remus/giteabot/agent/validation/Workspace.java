package org.remus.giteabot.agent.validation;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.filetransfer.BinaryFiles;
import org.remus.giteabot.agent.validation.model.CommandResult;
import org.remus.giteabot.repository.model.HttpCredentials;
import org.remus.giteabot.repository.model.RepositoryCredentials;
import org.remus.giteabot.repository.model.RepositoryUser;
import org.remus.giteabot.repository.model.SshCredentials;
import org.remus.giteabot.util.TextSupport;
import org.remus.giteabot.util.WorkspacePaths;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * A local checkout the bot works in, created by {@link WorkspaceService}.
 * <p>
 * It runs Git in its directory and holds the credentials in memory only: no token, password
 * or SSH private key is ever written to a file. A remote command receives an HTTP token through
 * its environment, and an SSH key through an {@link SshAgent} that lives only as long as the
 * command. {@link #close()} removes the private temporary parent.
 */
@Slf4j
public class Workspace implements AutoCloseable {

    private static final String REPOSITORY_DIRECTORY_NAME = "repository";
    private static final String CLOSED_MESSAGE = "Workspace was already cleaned up";

    private static final Set<PosixFilePermission> OWNER_DIRECTORY_PERMISSIONS = Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE);

    private final Path directory;
    private final Path root;
    private final Consumer<Workspace> onCleanedUp;
    private final RepositoryUser repositoryUser;
    private String repositoryRemote;
    private RepositoryCredentials repositoryCredentials;
    private boolean usesAuthorizationHeader;
    private volatile boolean closed;
    private final Map<String, AssetSource> assetSources = new LinkedHashMap<>();

    record AssetSource(String path, String url, String sha256) { }

    /**
     * @param root           the private temporary parent, which contains the repository directory
     * @param repositoryUser the commit identity
     * @param onCleanedUp    called once the directory is gone
     */
    Workspace(Path root, RepositoryUser repositoryUser, Consumer<Workspace> onCleanedUp) {
        this.root = root;
        this.repositoryUser = repositoryUser;
        this.directory = root.resolve(REPOSITORY_DIRECTORY_NAME);
        this.onCleanedUp = onCleanedUp;
    }

    private Workspace(Path directory) {
        this.root = null;
        this.repositoryUser = null;
        this.directory = directory;
        this.onCleanedUp = workspace -> { };
    }

    /**
     * Wraps a directory {@link WorkspaceService} did not prepare, e.g. the sandboxed PR test
     * workspace. Local Git commands work, but it has no credentials to reach a remote, and
     * {@link #close()} leaves the directory in place.
     */
    public static Workspace unmanaged(Path directory) {
        return new Workspace(directory);
    }

    /** The directory of the checkout. */
    public Path path() {
        return directory;
    }

    /**
     * Resolves a caller-supplied repository-relative path inside the checkout, rejecting anything
     * that would escape it (see {@link WorkspacePaths#resolveInsideWorkspace}).
     *
     * @return the normalized absolute path; it may not exist yet
     * @throws PathRejectedException if the path is blank or escapes the workspace
     */
    public Path resolve(String relativePath) throws PathRejectedException {
        try {
            return WorkspacePaths.resolveInsideWorkspace(directory, relativePath);
        } catch (IllegalArgumentException e) {
            throw new PathRejectedException(e.getMessage(), e);
        }
    }

    /**
     * Commits all changes in the workspace and pushes them to the remote.
     * <p>
     * If {@code createNewBranch} is {@code true} a new local branch is created first
     * ({@code git checkout -b branchName}).  Otherwise the workspace is assumed to be
     * already on the target branch (cloned with {@code --branch branchName}).
     *
     * @param branchName      Name of the target branch (new or existing)
     * @param commitMessage   Commit message
     * @param createNewBranch {@code true} to create the branch before committing
     * @return {@code true} if commit and push succeeded
     */
    public boolean commitAndPush(String branchName, String commitMessage, boolean createNewBranch) {
        return commitAndPush(branchName, commitMessage, createNewBranch, () -> { });
    }

    /**
     * Runs the caller's live write check immediately before push; exceptions abort
     * publication. The original overload preserves the contract of other workflows.
     */
    public synchronized boolean commitAndPush(String branchName, String commitMessage, boolean createNewBranch,
                                              Runnable beforePush) {
        if (closed || repositoryCredentials == null) {
            log.error("Cannot commit a closed workspace or one without authentication state: {}", directory);
            return false;
        }

        if (createNewBranch) {
            CommandResult checkoutResult = git(15, "checkout", "-b", branchName);
            if (!checkoutResult.success()) {
                log.error("Failed to create branch '{}': {}", branchName, checkoutResult.output());
                return false;
            }
        }

        CommandResult addResult = git(15, "add", "-A");
        if (!addResult.success()) {
            log.error("git add -A failed: {}", addResult.output());
            return false;
        }

        commitMessage = withAssetSourceTrailers(commitMessage);

        // The identity is passed only to this commit: the environment overrides any
        // user.*, author.* or committer.* entry the workspace's .git/config may contain.
        CommandResult commitResult = GitCommandRunner.run(directory.toFile(),
                new String[]{"git", "commit", "-m", commitMessage}, 15, Map.of(
                        "GIT_AUTHOR_NAME", repositoryUser.displayName(),
                        "GIT_AUTHOR_EMAIL", repositoryUser.email(),
                        "GIT_COMMITTER_NAME", repositoryUser.displayName(),
                        "GIT_COMMITTER_EMAIL", repositoryUser.email()));
        if (!commitResult.success()) {
            // "nothing to commit" is not a real error
            if (commitResult.output().contains("nothing to commit")) {
                log.warn("Nothing to commit in workspace — no file changes were made");
                return false;
            }
            log.error("git commit failed: {}", commitResult.output());
            return false;
        }

        // The check may do network I/O under this workspace's lock. Keep it with
        // the push so cleanup cannot release authentication between them.
        beforePush.run();
        CommandResult pushResult = gitRemote(60, "push", "origin", branchName);
        if (!pushResult.success()) {
            log.error("git push failed: {}", pushResult.output());
            return false;
        }

        log.info("Successfully committed and pushed to branch '{}'", branchName);
        return true;
    }

    public synchronized void recordAssetSource(String path, String url, String sha256) {
        assetSources.remove(path);
        assetSources.put(path, new AssetSource(path, url, sha256));
    }

    /** One {@code Asset-Source} trailer per recorded download whose file is present and unchanged. */
    public synchronized String withAssetSourceTrailers(String commitMessage) {
        List<String> trailers = new ArrayList<>();
        for (AssetSource source : List.copyOf(assetSources.values())) {
            Path file = directory.resolve(source.path());
            try {
                if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                        && source.sha256().equals(BinaryFiles.sha256(file))) {
                    trailers.add("Asset-Source: " + source.path() + " " + source.url() + " sha256:" + source.sha256());
                }
            } catch (IOException e) {
                log.warn("Could not hash downloaded file {}: {}", source.path(), e.getMessage());
            }
        }
        if (trailers.isEmpty()) {
            return commitMessage;
        }
        return commitMessage.stripTrailing() + "\n\n" + String.join("\n", trailers);
    }

    /** Fails closed: when Git cannot answer, the path counts as ignored. */
    public boolean isIgnored(String relativePath) {
        CommandResult result = git(10, "check-ignore", "--verbose", "--non-matching", "--", relativePath);
        // --non-matching prints "::\t<path>" for a path no pattern matches.
        return result.output() == null || !result.output().strip().startsWith("::");
    }

    /**
     * Stages changes to include new/deleted files in a bounded comment preview.
     * Call after checking the allowed file scope and before committing.
     */
    public String stagedDiff() {
        CommandResult add = git(15, "add", "-A");
        if (!add.success()) {
            throw new IllegalStateException("Cannot stage changes: " + add.output());
        }
        CommandResult diff = git(15, "diff", "--cached", "--no-ext-diff", "--no-textconv", "--no-color", "HEAD", "--");
        if (!diff.success()) {
            throw new IllegalStateException("Cannot read staged diff: " + diff.output());
        }
        return diff.output();
    }

    /**
     * Returns whether the workspace contains changes that Git would commit.
     * Empty directories are intentionally ignored by Git and therefore return {@code false}.
     */
    public boolean hasUncommittedChanges() {
        CommandResult statusResult = git(10, "status", "--porcelain");
        if (!statusResult.success()) {
            log.warn("Could not inspect workspace git status: {}", statusResult.output());
            return true;
        }
        return !statusResult.output().isBlank();
    }

    /**
     * Identifies the content {@link #commitAndPush} would commit right now: the ID of the Git tree
     * holding every tracked and untracked file that is not ignored. Two equal fingerprints mean
     * nothing changed in between, whichever tool or script touched the files.
     *
     * <p>The tree is built in a temporary copy of the index, which lies next to the original in the
     * Git directory. The staging area therefore stays as it is: a merge in progress keeps its unmerged
     * entries, and a file that is ignored later on is not already staged for the commit.</p>
     *
     * @return the tree ID, or empty when Git could not determine it
     */
    public Optional<String> contentFingerprint() {
        CommandResult indexPath = git(10, "rev-parse", "--git-path", "index");
        if (!indexPath.success()) {
            log.warn("Could not locate the Git index of the workspace: {}", indexPath.output());
            return Optional.empty();
        }
        Path index = directory.resolve(indexPath.output().strip()).toAbsolutePath();
        Path temporaryIndex = index.resolveSibling("fingerprint-index-" + UUID.randomUUID());
        try {
            if (Files.exists(index)) {
                // Git compares file times with the time of the index to notice an edit that kept
                // a file's size, so the copy needs the original time.
                Files.copy(index, temporaryIndex, StandardCopyOption.COPY_ATTRIBUTES);
            }
            Map<String, String> environment = Map.of("GIT_INDEX_FILE", temporaryIndex.toString());
            CommandResult add = GitCommandRunner.run(directory.toFile(),
                    new String[]{"git", "add", "-A"}, 60, environment);
            if (!add.success()) {
                log.warn("Could not index the workspace for its fingerprint: {}", add.output());
                return Optional.empty();
            }
            CommandResult tree = GitCommandRunner.run(directory.toFile(),
                    new String[]{"git", "write-tree"}, 60, environment);
            if (!tree.success()) {
                log.warn("Could not compute the workspace fingerprint: {}", tree.output());
                return Optional.empty();
            }
            return Optional.of(tree.output().strip());
        } catch (IOException e) {
            log.warn("Could not compute the workspace fingerprint: {}", e.getMessage());
            return Optional.empty();
        } finally {
            deleteTemporaryIndex(temporaryIndex);
        }
    }

    private void deleteTemporaryIndex(Path temporaryIndex) {
        try {
            Files.deleteIfExists(temporaryIndex);
        } catch (IOException e) {
            log.warn("Could not delete the temporary Git index {}: {}", temporaryIndex, e.getMessage());
        }
    }

    /**
     * Returns the workspace-relative paths of every file Git currently sees as
     * changed (added, modified, renamed or untracked).
     * Parsed from {@code git status --porcelain}; rename entries surface their
     * destination path. Used by callers that need to assert which files are
     * about to be committed — e.g. the unit-test workflow's pre-commit guard.
     *
     * @return the changed paths (forward slashes), never {@code null}.
     */
    public List<String> listChangedFiles() {
        List<String> changed = new ArrayList<>();
        CommandResult statusResult = git(10, "status", "--porcelain");
        if (!statusResult.success() || statusResult.output() == null) {
            log.warn("Could not list changed files via git status: {}",
                    statusResult.output());
            return changed;
        }
        for (String line : statusResult.output().split("\\R")) {
            if (line.isBlank()) {
                continue;
            }
            // Porcelain v1 format: "XY <path>" or "XY <old> -> <new>".
            String entry = line.length() > 3 ? line.substring(3).trim() : line.trim();
            int arrow = entry.indexOf(" -> ");
            if (arrow >= 0) {
                entry = entry.substring(arrow + 4).trim();
            }
            // Drop surrounding quotes Git adds for paths with special chars.
            if (entry.length() >= 2 && entry.startsWith("\"") && entry.endsWith("\"")) {
                entry = entry.substring(1, entry.length() - 1);
            }
            if (!entry.isBlank()) {
                changed.add(entry.replace('\\', '/'));
            }
        }
        return changed;
    }

    /**
     * Returns a {@code git diff --stat} style summary of the
     * uncommitted changes. Used by the optional
     * Critic / Reflection step to give the LLM a compact view of what is
     * about to be committed without paying for the full diff.
     *
     * @return a textual summary, possibly empty; never {@code null}.
     */
    public String diffStat() {
        CommandResult result = git(15, "diff", "--stat", "HEAD");
        if (!result.success()) {
            log.debug("git diff --stat failed: {}", result.output());
            return "";
        }
        String out = result.output();
        return out == null ? "" : out.strip();
    }

    /**
     * Removes the workspace and its private temporary parent. A failed removal is logged
     * and retried by {@link WorkspaceService} before it creates the next workspace.
     */
    @Override
    public void close() {
        cleanup();
    }

    /**
     * Same as {@link #close()}, reporting whether the workspace is gone.
     */
    synchronized boolean cleanup() {
        closed = true;
        repositoryRemote = null;
        repositoryCredentials = null;
        if (root == null) {
            return true;
        }
        try {
            deleteDirectory(root);
            onCleanedUp.accept(this);
            log.debug("Cleaned up workspace: {}", directory);
            return true;
        } catch (IOException | RuntimeException e) {
            log.warn("Failed to clean up workspace {}: {}", directory, e.getMessage());
            return false;
        }
    }

    boolean closed() {
        return closed;
    }

    /** The private temporary parent, or {@code null} if unmanaged. */
    Path root() {
        return root;
    }

    String repositoryRemote() {
        return repositoryRemote;
    }

    /** The commit identity, or {@code null} for an unmanaged workspace. */
    RepositoryUser repositoryUser() {
        return repositoryUser;
    }

    void setAuthentication(String repositoryRemote, RepositoryCredentials repositoryCredentials,
                           boolean usesAuthorizationHeader) {
        this.repositoryRemote = repositoryRemote;
        this.repositoryCredentials = repositoryCredentials;
        this.usesAuthorizationHeader = usesAuthorizationHeader;
    }

    /** Initializes an empty repository as the checkout, in the private temporary parent. */
    CommandResult init() {
        return GitCommandRunner.run(root.toFile(),
                new String[]{"git", "init", "-q", directory.getFileName().toString()}, 15);
    }

    /**
     * Runs a local Git command in the checkout. Fails once a managed workspace is closed, as
     * its directory is gone; an unmanaged directory stays in place and remains usable.
     */
    CommandResult git(int timeoutSeconds, String... gitArgs) {
        if (closed && root != null) {
            return new CommandResult(false, CLOSED_MESSAGE);
        }
        return GitCommandRunner.run(directory.toFile(), withGitConfig(new String[0], gitArgs), timeoutSeconds);
    }

    /** Runs a Git command that reaches the remote in the checkout. */
    CommandResult gitRemote(int timeoutSeconds, String... gitArgs) {
        return gitRemote(directory.toFile(), timeoutSeconds, gitArgs);
    }

    /** Runs a Git command that reaches the remote in {@code workDir}, e.g. a clone in the parent. */
    synchronized CommandResult gitRemote(File workDir, int timeoutSeconds, String... gitArgs) {
        if (closed) {
            return new CommandResult(false, CLOSED_MESSAGE);
        }
        if (repositoryCredentials == null) {
            return new CommandResult(false, "Workspace authentication is unavailable");
        }
        try (RemoteAuthentication authentication = remoteAuthentication(timeoutSeconds)) {
            return GitCommandRunner.run(workDir, withGitConfig(authentication.gitConfig(), gitArgs),
                    timeoutSeconds, authentication.environment());
        } catch (IOException e) {
            return new CommandResult(false, "Failed to prepare Git authentication: " + e.getMessage());
        }
    }

    /** Fetches {@code branch} from origin into {@code refs/remotes/origin/<branch>}. */
    public CommandResult fetchBranch(String branch) {
        return gitRemote(60, "fetch", "origin", "refs/heads/" + branch + ":refs/remotes/origin/" + branch);
    }

    // ---- authentication ---------------------------------------------------

    /**
     * What one remote Git command needs to authenticate: {@code -c} arguments, extra
     * environment, and the SSH agent to stop once it is done. None of it holds a secret on
     * disk; secrets travel only in the environment or in the agent's memory.
     */
    record RemoteAuthentication(String[] gitConfig, Map<String, String> environment, SshAgent sshAgent)
            implements AutoCloseable {

        static final RemoteAuthentication NONE = new RemoteAuthentication(new String[0], Map.of(), null);

        @Override
        public void close() {
            if (sshAgent != null) {
                sshAgent.close();
            }
        }
    }

    /**
     * Prepares the authentication of one remote command; the caller closes the result
     * once the command is done.
     *
     * @param timeoutSeconds the command's budget, which bounds how long an SSH key stays loaded
     */
    RemoteAuthentication remoteAuthentication(int timeoutSeconds) throws IOException {
        return switch (repositoryCredentials) {
            case HttpCredentials http -> httpAuthentication(http);
            case SshCredentials ssh -> sshAuthentication(ssh, timeoutSeconds);
        };
    }

    private RemoteAuthentication httpAuthentication(HttpCredentials credentials) {
        String origin = httpOrigin(repositoryRemote);
        if (TextSupport.isBlank(credentials.password()) || origin == null) {
            return RemoteAuthentication.NONE;
        }
        if (usesAuthorizationHeader) {
            return new RemoteAuthentication(new String[0],
                    authorizationHeaderEnvironment(repositoryRemote, credentials), null);
        }
        // Scoped to the remote's protocol and host, so Git never offers the token elsewhere.
        // GitCommandRunner has already reset any inherited helper.
        return new RemoteAuthentication(
                new String[]{"-c", "credential." + origin + ".helper=" + CREDENTIAL_HELPER},
                Map.of("GITBOT_GIT_USERNAME", credentials.hasUsername() ? credentials.username() : "oauth2",
                        "GITBOT_GIT_PASSWORD", credentials.password()),
                null);
    }

    /**
     * Returns {@code scheme://authority} of an HTTP(S) remote, with the scheme lower-cased; otherwise
     * {@code null}. The authority is split without {@code java.net.URI} because Git accepts remote
     * paths containing characters such as {@code ^} that {@code java.net.URI} rejects; rejecting
     * them would silently disable authentication for those remotes.
     */
    private static String httpOrigin(String remote) {
        if (remote == null) {
            return null;
        }
        int schemeEnd = remote.indexOf("://");
        if (schemeEnd < 0) {
            return null;
        }
        String scheme = remote.substring(0, schemeEnd).toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http")) {
            return null;
        }
        int authorityStart = schemeEnd + 3;
        int authorityEnd = remote.length();
        for (int i = authorityStart; i < remote.length(); i++) {
            char c = remote.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                authorityEnd = i;
                break;
            }
        }
        if (authorityEnd == authorityStart) {
            return null;
        }
        return scheme + "://" + remote.substring(authorityStart, authorityEnd);
    }

    /**
     * A credential helper that answers {@code get} with the username and token from its
     * environment, and ignores {@code store} and {@code erase}. Git runs it through the shell
     * and appends the operation as {@code $1}; the token never appears in the arguments.
     */
    static final String CREDENTIAL_HELPER = """
            !f() { test "$1" = get && \
            printf 'username=%s\\npassword=%s\\n' "$GITBOT_GIT_USERNAME" "$GITBOT_GIT_PASSWORD"; }; f""";

    /**
     * Environment that makes Git send the token as a pre-emptive
     * {@code Authorization: Basic} header, scoped to the workspace remote.
     * Passed via {@code GIT_CONFIG_*} rather than {@code -c} so the token never
     * appears in the process arguments, and never persisted to {@code .git/config}.
     */
    private static Map<String, String> authorizationHeaderEnvironment(String remote, HttpCredentials credentials) {
        String username = credentials.hasUsername() ? credentials.username() : "";
        String basic = Base64.getEncoder().encodeToString(
                (username + ":" + credentials.password()).getBytes(StandardCharsets.UTF_8));
        return Map.of(
                "GIT_CONFIG_COUNT", "1",
                "GIT_CONFIG_KEY_0", "http." + remote + ".extraheader",
                "GIT_CONFIG_VALUE_0", "Authorization: Basic " + basic);
    }

    /** Loads the private key into a fresh {@link SshAgent}, which also pins the host keys. */
    private RemoteAuthentication sshAuthentication(SshCredentials credentials, int timeoutSeconds)
            throws IOException {
        if (TextSupport.isBlank(credentials.privateKey()) || TextSupport.isBlank(credentials.knownHosts())) {
            throw new IOException("SSH private key and known_hosts are required");
        }
        SshAgent agent = SshAgent.start(normalizeLines(credentials.privateKey()),
                normalizeLines(credentials.knownHosts()), timeoutSeconds + SshAgent.KEY_LIFETIME_MARGIN_SECONDS);
        String sshCommand = """
                ssh -F /dev/null -i %s -o UserKnownHostsFile=%s \
                -o GlobalKnownHostsFile=/dev/null -o IdentitiesOnly=yes -o IdentityAgent=%s \
                -o BatchMode=yes -o StrictHostKeyChecking=yes""".formatted(
                shellQuote(agent.publicKeyFile()), shellQuote(agent.knownHostsFile()), shellQuote(agent.socket()));
        return new RemoteAuthentication(new String[]{"-c", "core.sshCommand=" + sshCommand}, Map.of(), agent);
    }

    static String[] withGitConfig(String[] gitConfig, String... gitArgs) {
        String[] command = new String[1 + gitConfig.length + gitArgs.length];
        command[0] = "git";
        System.arraycopy(gitConfig, 0, command, 1, gitConfig.length);
        System.arraycopy(gitArgs, 0, command, 1 + gitConfig.length, gitArgs.length);
        return command;
    }

    /** Restricts a directory to its owner where the host filesystem supports it. */
    static void restrictToOwner(Path directory) throws IOException {
        try {
            Files.setPosixFilePermissions(directory, OWNER_DIRECTORY_PERMISSIONS);
            return;
        } catch (UnsupportedOperationException ignored) {
            // Use the native ACL view when POSIX permissions are unavailable.
        }
        AclFileAttributeView aclView = Files.getFileAttributeView(
                directory, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (aclView == null) {
            throw new IOException("Owner-only permissions are unsupported for " + directory);
        }
        AclEntry ownerAccess = AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(Files.getOwner(directory, LinkOption.NOFOLLOW_LINKS))
                .setPermissions(AclEntryPermission.values())
                .build();
        aclView.setAcl(List.of(ownerAccess));
    }

    void deleteDirectory(Path dir) throws IOException {
        if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        List<Path> paths;
        try (var stream = Files.walk(dir)) {
            paths = stream.sorted(Comparator.reverseOrder()).toList();
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        IOException failure = null;
        for (Path path : paths) {
            try {
                Files.delete(path);
            } catch (IOException e) {
                log.warn("Failed to delete {}: {}", path, e.getMessage());
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static String normalizeLines(String content) {
        String normalized = content.replace("\r\n", "\n").replace('\r', '\n');
        return normalized.endsWith("\n") ? normalized : normalized + "\n";
    }

    private static String shellQuote(Path value) {
        return "'" + value.toAbsolutePath().normalize().toString().replace("'", "'\"'\"'") + "'";
    }
}
