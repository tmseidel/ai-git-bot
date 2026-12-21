package org.remus.giteabot.agent.validation;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.agent.validation.model.PullRequestWorkspaceMode;
import org.remus.giteabot.agent.validation.model.WorkspaceResult;
import org.remus.giteabot.repository.RepositoryApiClient;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.repository.TestPlatforms;
import org.remus.giteabot.repository.model.HttpCredentials;
import org.remus.giteabot.repository.model.PullRequestHead;
import org.remus.giteabot.repository.model.RepositoryUser;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
@ExtendWith(MockitoExtension.class)
class WorkspaceServiceTest {
    /** Clone budget for the local fixture repositories, which are tiny. */
    private static final int CLONE_TIMEOUT_SECONDS = 60;

    private WorkspaceService workspaceService;
    @Mock
    private RepositoryApiClient repositoryClient;
    @Mock
    private RepositoryPlatform platform;
    @TempDir
    Path tempDir;

    @BeforeEach
    void createWorkspaceService() {
        workspaceService = new WorkspaceService(new WorkspaceProperties(null, CLONE_TIMEOUT_SECONDS));
        lenient().when(platform.getClient()).thenReturn(repositoryClient);
        // Mirrors the interface default so a fixture can publish refs/pull/<n>/head
        // without every test restating it; the GitLab override has its own test.
        lenient().when(repositoryClient.getPullRequestHeadRef(any()))
                .thenAnswer(invocation -> "refs/pull/" + invocation.getArgument(0) + "/head");
    }
    @Test
    void prepareWorkspace_fallsBackToPrHeadRef_whenBranchCloneFails() throws Exception {
        // Create a bare repo with a main branch and a refs/pull/42/head ref
        Path remoteDir = createBareRepository("pr", "pr content");
        // Push the same commit as a simulated PR head ref
        pushMainAs("pr", "refs/pull/42/head");

        // Now clone with a branch that does NOT exist in the remote, but prNumber=42
        // The --branch clone will fail, triggering the PR ref fallback
        RepositoryApiClient client = repositoryClient(remoteDir.toAbsolutePath().toString());
        WorkspaceResult result = workspaceService.prepareWorkspace(
                platform, "any", "any", "nonexistent-branch", 42L);

        assertThat(result.success()).isTrue();
        assertThat(result.workspace().path()).isNotNull();

        // Verify the fallback created a real local branch, not detached HEAD
        assertThat(TestGit.output(result.workspace().path(), "rev-parse", "--abbrev-ref", "HEAD"))
                .isEqualTo("nonexistent-branch");

        String content = Files.readString(result.workspace().path().resolve("README.md"));
        assertThat(content).isEqualTo("pr content");

        verify(platform, times(1)).getRepositoryRemote("any", "any");
        verify(platform, times(1)).getCredentials();

        result.workspace().close();
    }

    @Test
    void prepareWorkspace_fetchesTheProvidersPullRequestHeadRef() throws Exception {
        // GitLab publishes the head commit under refs/merge-requests/<n>/head, so the
        // fallback must ask the client for the ref instead of hardcoding refs/pull/.
        Path remoteDir = createBareRepository("gitlab", "merge request content");
        pushMainAs("gitlab", "refs/merge-requests/77/head");

        RepositoryApiClient client = repositoryClient(remoteDir.toAbsolutePath().toString());
        when(client.getPullRequestHeadRef(77L)).thenReturn("refs/merge-requests/77/head");

        WorkspaceResult result = workspaceService.prepareWorkspace(
                platform, "any", "any", "nonexistent-branch", 77L);

        assertThat(result.success()).isTrue();
        assertThat(Files.readString(result.workspace().path().resolve("README.md")))
                .isEqualTo("merge request content");

        result.workspace().close();
    }

    @Test
    void prepareWorkspace_fallbackRetainsExactlyOneWorkspaceDirectory() throws Exception {
        // Regression for the agentic review BLOCKER: when the branch clone fails
        // and the PR-ref fallback kicks in, the first workspace attempt must be
        // fully removed before the second is created — otherwise a partial
        // deletion could orphan the first attempt's directory.
        Path workspaceBaseDir = tempDir.resolve("sandbox-workspaces");
        workspaceService = new WorkspaceService(new WorkspaceProperties(workspaceBaseDir.toString(), CLONE_TIMEOUT_SECONDS));

        Path remoteDir = createBareRepository("pr", "pr content");
        pushMainAs("pr", "refs/pull/42/head");

        WorkspaceResult result = workspaceService.prepareWorkspace(
                platform(remoteDir.toAbsolutePath().toString()),
                "any", "any", "nonexistent-branch", 42L);

        assertThat(result.success()).isTrue();

        try (var children = Files.list(workspaceBaseDir)) {
            assertThat(children
                    .filter(path -> path.getFileName().toString().startsWith("agent-workspace-"))
                    .count())
                    .isEqualTo(1);
        }

        result.workspace().close();

        try (var children = Files.list(workspaceBaseDir)) {
            assertThat(children
                    .filter(path -> path.getFileName().toString().startsWith("agent-workspace-"))
                    .count())
                    .isZero();
        }
    }

    @Test
    void preparePullRequestWorkspace_clonesForkHeadBranchFromSourceRepository() throws Exception {
        // The reported failure: a fork PR whose head branch exists only in the
        // contributor's fork, under a name that is not a plain shell token.
        String headBranch = "`libc.obj`--always-recreate-file-if-it-opened-not-for-append,"
                + "-else-only-if-file-not-exist";
        createBareRepository("target", "target content");
        Path forkRemote = createBareRepository("fork", "fork main content");
        Path forkSource = tempDir.resolve("fork-source");
        TestGit.run(forkSource, "checkout", "-b", headBranch);
        Files.writeString(forkSource.resolve("README.md"), "fork pr content");
        TestGit.run(forkSource, "add", "README.md");
        TestGit.run(forkSource, "commit", "-m", "fork pr commit");
        TestGit.run(forkSource, "push", "origin", headBranch);

        when(repositoryClient.requiresAuthoritativePullRequestHead()).thenReturn(true);
        when(repositoryClient.getPullRequestHead("base", "project", 769L, headBranch))
                .thenReturn(new PullRequestHead("contributor", "project", headBranch,
                        TestGit.output(forkRemote, "rev-parse", "refs/heads/" + headBranch)));
        when(platform.getRepositoryRemote("contributor", "project"))
                .thenReturn(forkRemote.toString());
        when(platform.getCredentials())
                .thenReturn(new HttpCredentials(null, "dummy-token"));

        WorkspaceResult result = workspaceService.preparePullRequestWorkspace(
                platform, "base", "project", headBranch, 769L,
                PullRequestWorkspaceMode.READ_ONLY);

        assertThat(result.success()).isTrue();
        assertThat(TestGit.output(result.workspace().path(), "rev-parse", "--abbrev-ref", "HEAD"))
                .isEqualTo(headBranch);
        assertThat(Files.readString(result.workspace().path().resolve("README.md")))
                .isEqualTo("fork pr content");
        // The target repository must not be touched for a fork PR: that clone can
        // only fail because the contributor's branch does not live there.
        verify(platform, never()).getRepositoryRemote("base", "project");
        result.workspace().close();
    }

    @Test
    void preparePullRequestWorkspace_fallsBackToTargetPrRefWhenForkHeadIsGone() throws Exception {
        // The contributor deleted the branch but the PR is still open: the target
        // repository's refs/pull/<n>/head still carries the reviewed commit.
        Path targetRemote = createBareRepository("target", "pr head content");
        TestGit.run(targetRemote, "update-ref", "refs/pull/9/head", "refs/heads/main");
        Path forkRemote = createBareRepository("fork", "fork main content");

        when(repositoryClient.requiresAuthoritativePullRequestHead()).thenReturn(true);
        when(repositoryClient.getPullRequestHead("base", "project", 9L, "deleted-branch"))
                .thenReturn(new PullRequestHead("contributor", "project", "deleted-branch", null));
        when(platform.getRepositoryRemote("contributor", "project"))
                .thenReturn(forkRemote.toString());
        when(platform.getRepositoryRemote("base", "project"))
                .thenReturn(targetRemote.toString());
        when(platform.getCredentials())
                .thenReturn(new HttpCredentials(null, "dummy-token"));

        WorkspaceResult result = workspaceService.preparePullRequestWorkspace(
                platform, "base", "project", "deleted-branch", 9L,
                PullRequestWorkspaceMode.READ_ONLY);

        assertThat(result.success()).isTrue();
        assertThat(TestGit.output(result.workspace().path(), "rev-parse", "--abbrev-ref", "HEAD"))
                .isEqualTo("deleted-branch");
        assertThat(Files.readString(result.workspace().path().resolve("README.md")))
                .isEqualTo("pr head content");
        result.workspace().close();
    }

    @Test
    void preparePullRequestWorkspace_fallsBackToTargetPrRefWhenHeadLookupFails() throws Exception {
        Path targetRemote = createBareRepository("target", "pr head content");
        TestGit.run(targetRemote, "update-ref", "refs/pull/11/head", "refs/heads/main");

        when(repositoryClient.requiresAuthoritativePullRequestHead()).thenReturn(true);
        when(repositoryClient.getPullRequestHead("base", "project", 11L, "stale-branch"))
                .thenThrow(new IllegalStateException(
                        "Gitea pull request head branch 'renamed' does not match expected branch "
                                + "'stale-branch'"));
        when(platform.getRepositoryRemote("base", "project"))
                .thenReturn(targetRemote.toString());
        when(platform.getCredentials())
                .thenReturn(new HttpCredentials(null, "dummy-token"));

        WorkspaceResult result = workspaceService.preparePullRequestWorkspace(
                platform, "base", "project", "stale-branch", 11L,
                PullRequestWorkspaceMode.READ_ONLY);

        assertThat(result.success()).isTrue();
        assertThat(Files.readString(result.workspace().path().resolve("README.md")))
                .isEqualTo("pr head content");
        result.workspace().close();
    }

    @Test
    void preparePullRequestWorkspace_nonAuthoritativeProviderKeepsBranchClone() throws Exception {
        Path remoteDir = createBareRepository("target", "branch content");
        when(repositoryClient.requiresAuthoritativePullRequestHead()).thenReturn(false);
        when(platform.getRepositoryRemote("base", "project")).thenReturn(remoteDir.toString());
        when(platform.getCredentials())
                .thenReturn(new HttpCredentials(null, "dummy-token"));

        WorkspaceResult result = workspaceService.preparePullRequestWorkspace(
                platform, "base", "project", "main", 9L,
                PullRequestWorkspaceMode.READ_ONLY);

        assertThat(result.success()).isTrue();
        assertThat(Files.readString(result.workspace().path().resolve("README.md")))
                .isEqualTo("branch content");
        // Providers without authoritative head resolution must not gain a new API call.
        verify(repositoryClient, never()).getPullRequestHead(any(), any(), any(), any());
        result.workspace().close();
    }

    @Test
    void preparePullRequestWorkspace_pushBackPushesToTheForkBranch() throws Exception {
        Path targetRemote = createBareRepository("target", "target content");
        Path forkRemote = createBareRepository("fork", "fork content");
        String targetBefore = TestGit.output(targetRemote, "rev-parse", "refs/heads/main");
        String forkBefore = TestGit.output(forkRemote, "rev-parse", "refs/heads/main");

        when(repositoryClient.requiresAuthoritativePullRequestHead()).thenReturn(true);
        when(repositoryClient.getPullRequestHead("base", "project", 7L, "main"))
                .thenReturn(new PullRequestHead("contributor", "project", "main", forkBefore));
        when(platform.getRepositoryRemote("contributor", "project"))
                .thenReturn(forkRemote.toString());
        when(platform.getCredentials())
                .thenReturn(new HttpCredentials(null, "dummy-token"));
        when(platform.getUser("contributor")).thenReturn(TestPlatforms.USER);

        WorkspaceResult result = workspaceService.preparePullRequestWorkspace(
                platform, "base", "project", "main", 7L,
                PullRequestWorkspaceMode.PUSH_BACK);

        assertThat(result.success()).isTrue();
        Files.writeString(result.workspace().path().resolve("README.md"), "bot update");
        assertThat(result.workspace().commitAndPush("main", "docs: update", false)).isTrue();

        assertThat(TestGit.output(targetRemote, "rev-parse", "refs/heads/main")).isEqualTo(targetBefore);
        assertThat(TestGit.output(forkRemote, "rev-parse", "refs/heads/main")).isNotEqualTo(forkBefore);
        verify(platform, never()).getRepositoryRemote("base", "project");
        result.workspace().close();
    }

    @Test
    void preparePullRequestWorkspace_pushBackFailsClosedWhenHeadResolutionFails() {
        when(repositoryClient.requiresAuthoritativePullRequestHead()).thenReturn(true);
        when(repositoryClient.getPullRequestHead("base", "project", 7L, "main"))
                .thenThrow(new IllegalStateException("missing head repository"));

        WorkspaceResult result = workspaceService.preparePullRequestWorkspace(
                platform, "base", "project", "main", 7L,
                PullRequestWorkspaceMode.PUSH_BACK);

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("missing head repository");
        verify(platform, never()).getRepositoryRemote("base", "project");
        verify(platform, never()).getCredentials();
    }

    @Test
    void preparePullRequestWorkspace_pushBackFailsClosedWhenForkBranchIsGone() throws Exception {
        // A PUSH_BACK workspace must be a checkout of the head branch: the target
        // repository's PR ref is a valid read-only substitute, but pushing from it
        // would land in the wrong repository.
        Path targetRemote = createBareRepository("target", "pr head content");
        TestGit.run(targetRemote, "update-ref", "refs/pull/9/head", "refs/heads/main");
        Path forkRemote = createBareRepository("fork", "fork main content");

        when(repositoryClient.requiresAuthoritativePullRequestHead()).thenReturn(true);
        when(repositoryClient.getPullRequestHead("base", "project", 9L, "deleted-branch"))
                .thenReturn(new PullRequestHead("contributor", "project", "deleted-branch", null));
        when(platform.getRepositoryRemote("contributor", "project"))
                .thenReturn(forkRemote.toString());
        when(platform.getCredentials())
                .thenReturn(new HttpCredentials(null, "dummy-token"));

        WorkspaceResult result = workspaceService.preparePullRequestWorkspace(
                platform, "base", "project", "deleted-branch", 9L,
                PullRequestWorkspaceMode.PUSH_BACK);

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("contributor/project").contains("deleted-branch");
        verify(platform, never()).getRepositoryRemote("base", "project");
    }

    @Test
    void preparePullRequestWorkspace_pushBackNonAuthoritativeProviderKeepsPrRefFallback() throws Exception {
        Path remoteDir = createBareRepository("provider-target", "pr content");
        TestGit.run(remoteDir, "update-ref", "refs/pull/42/head", "refs/heads/main");
        when(repositoryClient.requiresAuthoritativePullRequestHead()).thenReturn(false);
        when(platform.getRepositoryRemote("base", "project")).thenReturn(remoteDir.toString());
        when(platform.getCredentials())
                .thenReturn(new HttpCredentials(null, "dummy-token"));

        WorkspaceResult result = workspaceService.preparePullRequestWorkspace(
                platform, "base", "project", "missing-branch", 42L,
                PullRequestWorkspaceMode.PUSH_BACK);

        assertThat(result.success()).isTrue();
        assertThat(TestGit.output(result.workspace().path(), "rev-parse", "--abbrev-ref", "HEAD"))
                .isEqualTo("missing-branch");
        result.workspace().close();
    }

    @Test
    void failedCleanupIsRetriedBeforeCreatingAnotherWorkspace() throws IOException {
        FailOnceCleanupWorkspaceService service = new FailOnceCleanupWorkspaceService();
        Workspace failed = service.createWorkspace(TestPlatforms.USER);

        assertThat(failed.cleanup()).isFalse();
        assertThat(failed.root()).exists();

        Workspace next = service.createWorkspace(TestPlatforms.USER);
        assertThat(failed.root()).doesNotExist();
        next.close();
    }

    @Test
    void prepareWorkspace_returnsFailureWhenProviderResolutionFailsWithoutAllocatingWorkspace() {
        Path workspaceBaseDir = tempDir.resolve("sandbox-workspaces");
        workspaceService = new WorkspaceService(new WorkspaceProperties(workspaceBaseDir.toString(), CLONE_TIMEOUT_SECONDS));
        when(platform.getRepositoryRemote("owner", "repo"))
                .thenThrow(new IllegalStateException("provider unavailable"));

        WorkspaceResult result = workspaceService.prepareWorkspace(
                platform, "owner", "repo", "main", null);

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("provider unavailable");
        assertThat(workspaceBaseDir).doesNotExist();
        verify(platform).getRepositoryRemote("owner", "repo");
        verify(platform, never()).getCredentials();
    }

    @Test
    void createWorkspace_usesConfiguredBaseDirectory() throws IOException {
        Path workspaceBaseDir = tempDir.resolve("sandbox-workspaces");
        workspaceService = new WorkspaceService(new WorkspaceProperties(workspaceBaseDir.toString(), CLONE_TIMEOUT_SECONDS));

        Workspace workspace = workspaceService.createWorkspace(TestPlatforms.USER);

        assertThat(workspace.path().startsWith(workspaceBaseDir.toAbsolutePath().normalize())).isTrue();
        assertThat(workspace.root().getParent()).isEqualTo(workspaceBaseDir.toAbsolutePath().normalize());

        workspace.close();

        assertThat(workspace.root()).doesNotExist();
        assertThat(workspaceBaseDir).exists();
    }

    @Test
    void prepareWorkspace_sendsBasicHeaderWhenProviderOptsIn() throws IOException {
        assertThat(prepareWorkspaceAuthorizationHeaders("/org/project/_git/repo", "pat", false, true))
                .containsOnly("Basic " + Base64.getEncoder().encodeToString(":pat".getBytes()));
    }

    @Test
    void prepareWorkspace_answersTheServersChallengeWithTheTokenFromTheCredentialHelper() throws IOException {
        assertThat(prepareWorkspaceAuthorizationHeaders("/owner/repo.git", "token", true, false))
                .containsOnly("Basic " + Base64.getEncoder().encodeToString("oauth2:token".getBytes()));
    }

    /**
     * Runs one workspace preparation against a loopback Git server and returns the
     * Authorization headers Git sent. When {@code challenge} is true the server first
     * answers 401 without a header; otherwise it records the header immediately.
     */
    private List<String> prepareWorkspaceAuthorizationHeaders(String repoPath, String token, boolean challenge,
                                                              boolean usesAuthorizationHeader) throws IOException {
        List<String> authorizationHeaders = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            if (challenge && authorization == null) {
                exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"git\"");
                exchange.sendResponseHeaders(401, -1);
            } else {
                authorizationHeaders.add(authorization);
                exchange.sendResponseHeaders(404, -1);
            }
            exchange.close();
        });
        server.start();
        try {
            String remote = "http://127.0.0.1:" + server.getAddress().getPort() + repoPath;
            when(platform.getRepositoryRemote("any", "any")).thenReturn(remote);
            when(platform.getCredentials()).thenReturn(new HttpCredentials(null, token));
            when(platform.usesGitAuthorizationHeader()).thenReturn(usesAuthorizationHeader);

            WorkspaceResult result = workspaceService.prepareWorkspace(
                    platform, "any", "any", "main", null);

            assertThat(result.success()).isFalse();
            return authorizationHeaders;
        } finally {
            server.stop(0);
        }
    }

    @Test
    void prepareWorkspace_shallowClonesByDefault() throws Exception {
        Path remoteDir = createBareRepository("shallow", "first");
        commitAndPush("shallow", "second");
        pushMainAs("shallow", "refs/heads/develop");

        WorkspaceResult result = workspaceService.prepareWorkspace(
                platform(remoteDir.toUri().toString()), "any", "any", "main", null);

        assertThat(result.success()).isTrue();
        Path checkout = result.workspace().path();
        assertThat(TestGit.output(checkout, "rev-parse", "--is-shallow-repository")).isEqualTo("true");
        assertThat(TestGit.output(checkout, "rev-list", "--count", "HEAD")).isEqualTo("1");
        assertThat(TestGit.output(checkout, "branch", "-r")).doesNotContain("origin/develop");
        result.workspace().close();
    }

    @Test
    void prepareWorkspace_clonesCompleteHistoryAndAllBranchesWhenFullCloneIsEnabled() throws Exception {
        // file:// so git honours --depth: it ignores the option for plain local paths,
        // which would make the shallow default and the full clone indistinguishable.
        Path remoteDir = createBareRepository("full", "first");
        commitAndPush("full", "second");
        pushMainAs("full", "refs/heads/develop");
        when(platform.isFullClone()).thenReturn(true);

        WorkspaceResult result = workspaceService.prepareWorkspace(
                platform(remoteDir.toUri().toString()), "any", "any", "main", null);

        assertThat(result.success()).isTrue();
        Path checkout = result.workspace().path();
        assertThat(TestGit.output(checkout, "rev-parse", "--is-shallow-repository")).isEqualTo("false");
        assertThat(TestGit.output(checkout, "rev-list", "--count", "HEAD")).isEqualTo("2");
        assertThat(TestGit.output(checkout, "branch", "-r")).contains("origin/develop");
        result.workspace().close();
    }

    @Test
    void prepareWorkspace_prRefFallbackAlsoClonesCompleteHistoryWhenFullCloneIsEnabled() throws Exception {
        Path remoteDir = createBareRepository("fullpr", "first");
        commitAndPush("fullpr", "second");
        pushMainAs("fullpr", "refs/pull/42/head");
        when(platform.isFullClone()).thenReturn(true);

        WorkspaceResult result = workspaceService.prepareWorkspace(
                platform(remoteDir.toUri().toString()), "any", "any", "nonexistent-branch", 42L);

        assertThat(result.success()).isTrue();
        assertThat(TestGit.output(result.workspace().path(), "rev-parse", "--is-shallow-repository"))
                .isEqualTo("false");
        result.workspace().close();
    }

    private Path createBareRepository(String name, String content) throws IOException {
        Path bare = tempDir.resolve(name + "-remote");
        Files.createDirectories(bare);
        TestGit.run(bare, "init", "--bare");
        Path source = tempDir.resolve(name + "-source");
        Files.createDirectories(source);
        TestGit.run(source, "init");
        TestGit.run(source, "config", "user.email", "test@example.com");
        TestGit.run(source, "config", "user.name", "Test User");
        TestGit.run(source, "branch", "-M", "main");
        Files.writeString(source.resolve("README.md"), content);
        TestGit.run(source, "add", "README.md");
        TestGit.run(source, "commit", "-m", "initial");
        TestGit.run(source, "remote", "add", "origin", bare.toString());
        TestGit.run(source, "push", "origin", "main");
        return bare;
    }

    /** Publishes the main commit of a {@link #createBareRepository} fixture under {@code ref} as well. */
    private void pushMainAs(String name, String ref) throws IOException {
        TestGit.run(tempDir.resolve(name + "-source"), "push", "origin", "main:" + ref);
    }

    /** Commits a new README version on main of a {@link #createBareRepository} fixture and pushes it. */
    private void commitAndPush(String name, String content) throws IOException {
        Path source = tempDir.resolve(name + "-source");
        Files.writeString(source.resolve("README.md"), content);
        TestGit.run(source, "commit", "-am", content);
        TestGit.run(source, "push", "origin", "main");
    }

    private RepositoryPlatform platform(String remote) {
        repositoryClient(remote);
        return platform;
    }

    private RepositoryApiClient repositoryClient(String remote) {
        when(platform.getRepositoryRemote("any", "any")).thenReturn(remote);
        when(platform.getCredentials())
                .thenReturn(new HttpCredentials(null, "dummy-token"));
        return repositoryClient;
    }

    private static final class FailOnceCleanupWorkspaceService extends WorkspaceService {

        FailOnceCleanupWorkspaceService() {
            super(new WorkspaceProperties(null, CLONE_TIMEOUT_SECONDS));
        }

        private boolean fail = true;

        @Override
        Workspace newWorkspace(Path workspaceRoot, RepositoryUser repositoryUser, Consumer<Workspace> onCleanedUp) {
            return new Workspace(workspaceRoot, repositoryUser, onCleanedUp) {
                @Override
                void deleteDirectory(Path dir) throws IOException {
                    if (fail) {
                        fail = false;
                        throw new IOException("simulated cleanup failure");
                    }
                    super.deleteDirectory(dir);
                }
            };
        }
    }
}
