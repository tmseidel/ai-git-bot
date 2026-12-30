package org.remus.giteabot.agent.validation;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.admin.SshCommandService;
import org.remus.giteabot.agent.validation.model.CommandResult;
import org.remus.giteabot.repository.TestPlatforms;
import org.remus.giteabot.repository.model.HttpCredentials;
import org.remus.giteabot.repository.model.RepositoryCredentials;
import org.remus.giteabot.repository.model.SshCredentials;
import org.remus.giteabot.util.ProcessSupport;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkspaceTest {

    private WorkspaceService workspaceService;
    @TempDir
    Path tempDir;

    @BeforeEach
    void createWorkspaceService() {
        workspaceService = new WorkspaceService(new WorkspaceProperties(null, 60));
    }

    @Test
    void close_leavesAnUnmanagedDirectoryInPlace() throws IOException {
        Path directory = Files.createDirectories(tempDir.resolve("workspace"));

        Workspace.unmanaged(directory).close();

        assertThat(directory).exists();
    }

    @Test
    void fetchBranch_rejectsWorkspaceWithoutAuthenticationState() {
        CommandResult result = Workspace.unmanaged(tempDir).fetchBranch("main");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).isEqualTo("Workspace authentication is unavailable");
    }

    @Test
    void gitRemote_rejectsAClosedWorkspace() throws IOException {
        Workspace workspace = workspaceService.createWorkspace(TestPlatforms.USER);
        workspace.setAuthentication("/tmp/remote", new HttpCredentials(null, ""), false);
        workspace.close();

        CommandResult result = workspace.gitRemote(15, "fetch", "origin");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).isEqualTo("Workspace was already cleaned up");
    }

    @Test
    void git_rejectsAClosedWorkspace() throws IOException {
        Workspace workspace = workspaceService.createWorkspace(TestPlatforms.USER);
        workspace.close();

        CommandResult result = workspace.git(15, "status");

        assertThat(result.success()).isFalse();
        assertThat(result.output()).isEqualTo("Workspace was already cleaned up");
    }

    @Test
    void git_keepsWorkingInAClosedUnmanagedDirectory() throws IOException, InterruptedException {
        initGitRepository(tempDir);
        Workspace workspace = Workspace.unmanaged(tempDir);
        workspace.close();

        assertThat(workspace.git(15, "status").success()).isTrue();
    }

    @Test
    void sshAuthentication_keepsPrivateKeyInAnAgentAndPinsHostKeys() throws Exception {
        assumeSshAgentAvailable();
        String privateKey = generateSshKey();
        Workspace workspace = authenticatedWorkspace("git@gitea.example.com:owner/repo.git",
                new SshCredentials(privateKey, "gitea.example.com ssh-ed25519 host-key"), false);

        Path socket;
        long agentPid;
        try (workspace; Workspace.RemoteAuthentication authentication = workspace.remoteAuthentication(60)) {
            SshAgent agent = authentication.sshAgent();
            socket = agent.socket();
            agentPid = agent.pid();
            assertThat(ProcessHandle.of(agentPid).map(ProcessHandle::isAlive)).contains(true);
            assertThat(authentication.environment()).isEmpty();
            assertThat(authentication.gitConfig()).containsExactly("-c", """
                    core.sshCommand=ssh -F /dev/null -i '%s' -o UserKnownHostsFile='%s' \
                    -o GlobalKnownHostsFile=/dev/null -o IdentitiesOnly=yes -o IdentityAgent='%s' \
                    -o BatchMode=yes -o StrictHostKeyChecking=yes""".formatted(
                    agent.publicKeyFile().toAbsolutePath(), agent.knownHostsFile().toAbsolutePath(),
                    socket.toAbsolutePath()));
            assertThat(Files.readString(agent.knownHostsFile()))
                    .isEqualTo("gitea.example.com ssh-ed25519 host-key\n");
            assertThat(Files.readString(agent.publicKeyFile())).startsWith("ssh-ed25519 ");
            assertThat(listAgentKeys(socket)).contains("ED25519");
            assertNoFileContains(workspace.root(), privateKeyBody(privateKey));
            assertNoFileContains(socket.getParent(), privateKeyBody(privateKey));
        }
        assertThat(ProcessHandle.of(agentPid).map(ProcessHandle::isAlive).orElse(false)).isFalse();
        assertThat(socket.getParent()).doesNotExist();
    }

    @Test
    void sshAgent_dropsTheKeyOnceItsLifetimeIsOver() throws Exception {
        assumeSshAgentAvailable();

        // ssh-agent computes the expiry in whole seconds, so a lifetime of N seconds keeps the
        // key for more than N - 1 seconds only; 3 leaves enough room for the first listing.
        try (SshAgent agent = SshAgent.start(generateSshKey(), "host ssh-ed25519 key\n", 3)) {
            assertThat(listAgentKeys(agent.socket())).contains("ED25519");
            Thread.sleep(3_500);
            assertThat(listAgentKeys(agent.socket())).contains("no identities");
        }
    }

    @Test
    void sshAuthentication_rejectsAnInvalidKeyWithoutLeavingFilesBehind() throws IOException {
        assumeSshAgentAvailable();
        Workspace workspace = authenticatedWorkspace("git@gitea.example.com:owner/repo.git",
                new SshCredentials("not a private key", "gitea.example.com ssh-ed25519 host-key"), false);
        Set<Path> agentDirectories = sshAgentDirectories();

        try (workspace) {
            assertThatThrownBy(() -> workspace.remoteAuthentication(60))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("ssh-add rejected the SSH private key");
            assertThat(workspace.root()).isEmptyDirectory();
            assertThat(sshAgentDirectories()).isEqualTo(agentDirectories);
        }
    }

    @Test
    void sshAgent_rejectsAPassphraseProtectedKeyWithoutWaitingForAPassphrase() throws Exception {
        assumeSshAgentAvailable();
        Path key = tempDir.resolve("encrypted-key");
        Process keygen = new ProcessBuilder("ssh-keygen", "-q", "-t", "ed25519", "-N", "secret",
                "-C", "workspace-test", "-f", key.toString()).redirectErrorStream(true).start();
        assertThat(keygen.waitFor(15, TimeUnit.SECONDS) && keygen.exitValue() == 0).isTrue();
        Set<Path> agentDirectories = sshAgentDirectories();

        long start = System.nanoTime();
        assertThatThrownBy(() -> SshAgent.start(Files.readString(key), "host ssh-ed25519 key\n", 60))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("without a passphrase");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
        assertThat(sshAgentDirectories()).isEqualTo(agentDirectories);
    }

    @Test
    void gitRemote_neverRunsACredentialHelperFromTheRepositoryConfig() throws Exception {
        List<String> authorizationHeaders = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            if (authorization == null) {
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
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            String remote = origin + "/owner/repo.git";
            Workspace workspace = authenticatedWorkspace(remote, new HttpCredentials(null, "token"), false);
            try (workspace) {
                Path directory = Files.createDirectories(workspace.path());
                initGitRepository(directory);
                TestGit.run(directory, "remote", "add", "origin", remote);
                // Code that ran in the workspace could plant helpers that would receive the
                // token's environment; Git must never run them.
                Path marker = tempDir.resolve("planted-helper-ran");
                String planted = "!f() { env > '" + marker + "'; }; f";
                TestGit.run(directory, "config", "credential.helper", planted);
                TestGit.run(directory, "config", "credential." + origin + ".helper", planted);

                assertThat(workspace.fetchBranch("main").success()).isFalse();

                assertThat(marker).doesNotExist();
                assertThat(authorizationHeaders).containsOnly(
                        "Basic " + Base64.getEncoder().encodeToString("oauth2:token".getBytes()));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void credentialHelper_answersWithTheTokenFromTheEnvironment() throws Exception {
        Workspace workspace = authenticatedWorkspace("https://git.example.com/owner/repo.git",
                new HttpCredentials(null, "test-token"), false);

        try (workspace; Workspace.RemoteAuthentication authentication = workspace.remoteAuthentication(60)) {
            assertThat(authentication.gitConfig()).containsExactly(
                    "-c", "credential.https://git.example.com.helper=" + Workspace.CREDENTIAL_HELPER);
            assertThat(authentication.environment())
                    .containsOnlyKeys("GITBOT_GIT_USERNAME", "GITBOT_GIT_PASSWORD")
                    .containsEntry("GITBOT_GIT_PASSWORD", "test-token");
            assertThat(workspace.root()).isEmptyDirectory();

            assertThat(credentialFill(authentication, "https", "git.example.com"))
                    .contains("username=oauth2\n", "password=test-token\n");
        }
    }

    @Test
    void credentialHelper_withholdsTheTokenFromOtherHostsAndProtocols() throws Exception {
        Workspace workspace = authenticatedWorkspace("https://git.example.com/owner/repo.git",
                new HttpCredentials(null, "test-token"), false);

        try (workspace; Workspace.RemoteAuthentication authentication = workspace.remoteAuthentication(60)) {
            assertThat(credentialFill(authentication, "https", "evil.example.com")).doesNotContain("test-token");
            assertThat(credentialFill(authentication, "http", "git.example.com")).doesNotContain("test-token");
        }
    }

    @Test
    void credentialHelper_preservesConfiguredUsernameWithUppercaseSchemeAndPort() throws Exception {
        Workspace workspace = authenticatedWorkspace("HTTPS://bitbucket.org:8443/owner/repo.git",
                new HttpCredentials("alice", "api-token"), false);

        try (workspace; Workspace.RemoteAuthentication authentication = workspace.remoteAuthentication(60)) {
            assertThat(credentialFill(authentication, "https", "bitbucket.org:8443"))
                    .contains("username=alice\n", "password=api-token\n");
        }
    }

    @Test
    void credentialHelper_scopesTheOriginForRemotePathsWithUriInvalidCharacters() throws Exception {
        Workspace workspace = authenticatedWorkspace("https://git.example.com/owner/My^Repo.git",
                new HttpCredentials("alice", "api-token"), false);

        try (workspace; Workspace.RemoteAuthentication authentication = workspace.remoteAuthentication(60)) {
            assertThat(authentication.gitConfig()).containsExactly(
                    "-c", "credential.https://git.example.com.helper=" + Workspace.CREDENTIAL_HELPER);
            assertThat(credentialFill(authentication, "https", "git.example.com"))
                    .contains("username=alice\n", "password=api-token\n");
        }
    }

    @Test
    void authorizationHeader_sendsTokenAsBasicHeaderWithoutCredentialHelper() throws IOException {
        String remote = "https://dev.azure.com/org/project/_git/repo";
        Workspace workspace = authenticatedWorkspace(remote, new HttpCredentials(null, "pat"), true);

        try (workspace; Workspace.RemoteAuthentication authentication = workspace.remoteAuthentication(60)) {
            assertThat(authentication.gitConfig()).isEmpty();
            assertThat(authentication.environment()).containsExactlyInAnyOrderEntriesOf(
                    Map.of(
                            "GIT_CONFIG_COUNT", "1",
                            "GIT_CONFIG_KEY_0", "http." + remote + ".extraheader",
                            "GIT_CONFIG_VALUE_0", "Authorization: Basic "
                                    + Base64.getEncoder().encodeToString(":pat".getBytes())));
        }
    }

    @Test
    void authorizationHeader_handlesRemotePathsWithUriInvalidCharacters() throws IOException {
        String remote = "https://dev.azure.com/contoso/My^Project/_git/repo";
        Workspace workspace = authenticatedWorkspace(remote, new HttpCredentials(null, "pat"), true);

        try (workspace; Workspace.RemoteAuthentication authentication = workspace.remoteAuthentication(60)) {
            assertThat(authentication.gitConfig()).isEmpty();
            assertThat(authentication.environment()).containsExactlyInAnyOrderEntriesOf(
                    Map.of(
                            "GIT_CONFIG_COUNT", "1",
                            "GIT_CONFIG_KEY_0", "http." + remote + ".extraheader",
                            "GIT_CONFIG_VALUE_0", "Authorization: Basic "
                                    + Base64.getEncoder().encodeToString(":pat".getBytes())));
        }
    }

    @Test
    void httpAuthentication_isEmptyForLocalRemotes() throws IOException {
        Workspace workspace = authenticatedWorkspace("/srv/git/repo.git", new HttpCredentials(null, "token"), false);

        try (workspace; Workspace.RemoteAuthentication authentication = workspace.remoteAuthentication(60)) {
            assertThat(authentication.gitConfig()).isEmpty();
            assertThat(authentication.environment()).isEmpty();
        }
    }

    private Workspace authenticatedWorkspace(String remote, RepositoryCredentials credentials,
                                             boolean usesAuthorizationHeader) throws IOException {
        Workspace workspace = workspaceService.createWorkspace(TestPlatforms.USER);
        workspace.setAuthentication(remote, credentials, usesAuthorizationHeader);
        return workspace;
    }

    /** The {@link SshAgent} directories currently in {@code java.io.tmpdir}. */
    private static Set<Path> sshAgentDirectories() throws IOException {
        try (var paths = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return paths.filter(path -> path.getFileName().toString().startsWith("ssh-agent-"))
                    .collect(Collectors.toSet());
        }
    }

    /** Asks Git, configured like a remote command, for the credentials of {@code protocol://host}. */
    private static String credentialFill(Workspace.RemoteAuthentication authentication, String protocol,
                                         String host) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(
                Workspace.withGitConfig(authentication.gitConfig(), "credential", "fill"));
        builder.environment().putAll(authentication.environment());
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        builder.environment().put("GIT_CONFIG_GLOBAL", "/dev/null");
        builder.environment().put("GIT_TERMINAL_PROMPT", "0");
        builder.environment().remove("GIT_ASKPASS");
        builder.environment().remove("SSH_ASKPASS");
        builder.redirectErrorStream(true);
        Process process = builder.start();
        try (var stdin = process.getOutputStream()) {
            stdin.write(("protocol=" + protocol + "\nhost=" + host + "\n\n").getBytes(StandardCharsets.UTF_8));
        }
        return ProcessSupport.waitFor(process, 10, TimeUnit.SECONDS, 64 * 1024).output();
    }

    private static void assumeSshAgentAvailable() {
        Assumptions.assumeTrue(ProcessSupport.isOnPath("ssh-agent") && ProcessSupport.isOnPath("ssh-add")
                && ProcessSupport.isOnPath("ssh-keygen"), "OpenSSH client tools are not installed");
    }

    private static String generateSshKey() {
        return new SshCommandService().generateKeyPair("workspace-test").privateKey();
    }

    private static String listAgentKeys(Path socket) throws Exception {
        ProcessBuilder builder = new ProcessBuilder("ssh-add", "-l").redirectErrorStream(true);
        builder.environment().put("SSH_AUTH_SOCK", socket.toString());
        Process process = builder.start();
        return ProcessSupport.waitFor(process, 10, TimeUnit.SECONDS, 64 * 1024).output();
    }

    /** The base64 body of an OpenSSH private key, which no file may contain. */
    private static String privateKeyBody(String privateKey) {
        return privateKey.lines().filter(line -> !line.startsWith("-----")).findFirst().orElseThrow();
    }

    private static void assertNoFileContains(Path directory, String secret) throws IOException {
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                assertThat(Files.readString(path)).as(path.toString()).doesNotContain(secret);
            }
        }
    }

    @Test
    void diffStat_summarizesUncommittedChanges() throws IOException, InterruptedException {
        initGitRepository(tempDir);
        Files.writeString(tempDir.resolve("README.md"), "changed");

        assertThat(Workspace.unmanaged(tempDir).diffStat())
                .contains("README.md")
                .contains("1 file changed");
    }

    @Test
    void diffStat_isEmptyWithoutChanges() throws IOException, InterruptedException {
        initGitRepository(tempDir);

        assertThat(Workspace.unmanaged(tempDir).diffStat()).isEmpty();
    }

    @Test
    void diffStat_isEmptyWhenGitFails() {
        assertThat(Workspace.unmanaged(tempDir).diffStat()).isEmpty();
    }

    @Test
    void stagedDiff_includesNewAndDeletedFiles() throws IOException, InterruptedException {
        initGitRepository(tempDir);
        Files.delete(tempDir.resolve("README.md"));
        Files.writeString(tempDir.resolve("NEW.md"), "new content");

        assertThat(Workspace.unmanaged(tempDir).stagedDiff())
                .contains("diff --git a/NEW.md b/NEW.md")
                .contains("+new content")
                .contains("diff --git a/README.md b/README.md")
                .contains("-initial");
    }

    @Test
    void stagedDiff_failsWhenGitFails() {
        assertThatThrownBy(() -> Workspace.unmanaged(tempDir).stagedDiff())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Cannot stage changes");
    }

    @Test
    void hasUncommittedChanges_detectsModifiedTrackedFile() throws IOException, InterruptedException {
        initGitRepository(tempDir);
        Path file = tempDir.resolve("README.md");
        Files.writeString(file, "changed");

        assertThat(Workspace.unmanaged(tempDir).hasUncommittedChanges()).isTrue();
    }

    @Test
    void hasUncommittedChanges_ignoresEmptyDirectory() throws IOException, InterruptedException {
        initGitRepository(tempDir);
        Files.createDirectories(tempDir.resolve("empty-dir"));

        assertThat(Workspace.unmanaged(tempDir).hasUncommittedChanges()).isFalse();
    }

    @Test
    void contentFingerprint_changesWithEveryKindOfFileChangeAndReturnsWithTheContent() throws Exception {
        initGitRepository(tempDir);
        Workspace workspace = Workspace.unmanaged(tempDir);
        Path readme = tempDir.resolve("README.md");
        String original = workspace.contentFingerprint().orElseThrow();

        Files.writeString(readme, "INITIAL"); // same size as before
        String modified = workspace.contentFingerprint().orElseThrow();
        Files.writeString(tempDir.resolve("helper.sh"), "echo hi");
        String untracked = workspace.contentFingerprint().orElseThrow();
        Files.delete(readme);
        String deleted = workspace.contentFingerprint().orElseThrow();

        assertThat(List.of(original, modified, untracked, deleted)).doesNotHaveDuplicates();
        Files.delete(tempDir.resolve("helper.sh"));
        Files.writeString(readme, "initial");
        assertThat(workspace.contentFingerprint()).contains(original);
    }

    @Test
    void contentFingerprint_ignoresIgnoredFilesAndLeavesTheStagingAreaAlone() throws Exception {
        initGitRepository(tempDir);
        Files.writeString(tempDir.resolve(".gitignore"), "target/\n");
        Workspace workspace = Workspace.unmanaged(tempDir);
        String before = workspace.contentFingerprint().orElseThrow();

        Files.createDirectories(tempDir.resolve("target"));
        Files.writeString(tempDir.resolve("target/app.jar"), "binary");

        assertThat(workspace.contentFingerprint()).contains(before);
        assertThat(workspace.git(10, "diff", "--cached", "--name-only").output()).isBlank();
        assertThat(tempDir.resolve(".git")).isDirectoryNotContaining("glob:**fingerprint-index*");
    }

    @Test
    void contentFingerprint_doesNotStageAFileThatIsIgnoredLater() throws Exception {
        initGitRepository(tempDir);
        Workspace workspace = Workspace.unmanaged(tempDir);
        Files.writeString(tempDir.resolve("build.log"), "output of the validation");

        workspace.contentFingerprint();
        Files.writeString(tempDir.resolve(".gitignore"), "build.log\n");

        TestGit.run(tempDir, "add", "-A");
        assertThat(workspace.git(10, "ls-files").output()).contains(".gitignore").doesNotContain("build.log");
    }

    @Test
    void contentFingerprint_keepsTheUnmergedEntriesOfAMerge() throws Exception {
        initGitRepository(tempDir);
        Path readme = tempDir.resolve("README.md");
        TestGit.run(tempDir, "checkout", "-b", "other");
        Files.writeString(readme, "other");
        TestGit.run(tempDir, "commit", "-am", "other");
        TestGit.run(tempDir, "checkout", "-");
        Files.writeString(readme, "ours");
        TestGit.run(tempDir, "commit", "-am", "ours");
        Workspace workspace = Workspace.unmanaged(tempDir);
        assertThat(workspace.git(10, "merge", "other").success()).isFalse();

        assertThat(workspace.contentFingerprint()).isPresent();

        assertThat(workspace.git(10, "ls-files", "--unmerged").output()).contains("README.md");
    }

    @Test
    void contentFingerprint_isEmptyWhenGitFails() {
        assertThat(Workspace.unmanaged(tempDir).contentFingerprint()).isEmpty();
    }

    @Test
    void commitAndPush_carriesYarnLockfileChanges() throws Exception {
        Workspace workspace = workspaceWithRemote();
        Path directory = workspace.path();
        String branch = TestGit.output(directory, "branch", "--show-current");
        Files.writeString(directory.resolve("package.json"),
                "{\"dependencies\": {\"left-pad\": \"1.3.0\"}}\n");
        Files.writeString(directory.resolve("yarn.lock"), "# yarn lockfile v1\n");

        try {
            assertThat(workspace.commitAndPush(branch, "chore: update dependencies", false)).isTrue();
            assertThat(TestGit.output(tempDir.resolve("remote"), "show", "--name-only", "--format=", branch))
                    .contains("package.json", "yarn.lock");
        } finally {
            workspace.close();
        }
    }

    @Test
    void commitAndPush_disablesWorkspaceHooks() throws Exception {
        Assumptions.assumeTrue(Files.getFileStore(tempDir).supportsFileAttributeView("posix"));
        Workspace workspace = workspaceWithRemote();
        String branch = TestGit.output(workspace.path(), "branch", "--show-current");

        Path hook = workspace.path().resolve(".git/hooks/pre-commit");
        Files.writeString(hook, "#!/bin/sh\nexit 1\n");
        Files.setPosixFilePermissions(hook, Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE));
        Files.writeString(workspace.path().resolve("README.md"), "changed");

        try {
            assertThat(workspace.commitAndPush(branch, "test commit", false)).isTrue();
        } finally {
            workspace.close();
        }
    }

    @Test
    void commitAndPush_usesBotGitIdentity() throws Exception {
        Workspace workspace = workspaceWithRemote();
        Path directory = workspace.path();
        String branch = TestGit.output(directory, "branch", "--show-current");
        // Repository config the workspace's code could have written must not change the identity
        TestGit.run(directory, "config", "author.name", "Planted Author");
        TestGit.run(directory, "config", "committer.email", "planted@example.com");
        Files.writeString(directory.resolve("README.md"), "changed");

        try {
            assertThat(workspace.commitAndPush(branch, "docs: update", false)).isTrue();
            assertThat(TestGit.output(tempDir.resolve("remote"), "log", "-1", "--format=%an <%ae>|%cn <%ce>", branch))
                    .isEqualTo("Bot <bot@example.com>|Bot <bot@example.com>");
            // The identity is not persisted into the workspace's repository config
            assertThat(TestGit.output(directory, "config", "user.name")).isEqualTo("Test User");
        } finally {
            workspace.close();
        }
    }

    @Test
    void commitAndPush_withoutWorkspaceStateDoesNotCreateCommit() throws Exception {
        initGitRepository(tempDir);
        String previousHead = TestGit.output(tempDir, "rev-parse", "HEAD");
        Files.writeString(tempDir.resolve("README.md"), "changed");

        assertThat(Workspace.unmanaged(tempDir).commitAndPush("main", "test commit", false)).isFalse();
        assertThat(TestGit.output(tempDir, "rev-parse", "HEAD")).isEqualTo(previousHead);
    }

    @Test
    void gitCommands_disableWorkspaceFsMonitor() throws Exception {
        initGitRepository(tempDir);
        Path monitorDirectory = tempDir.getParent().resolve(tempDir.getFileName() + "-fsmonitor");
        Files.createDirectories(monitorDirectory);
        Path marker = monitorDirectory.resolve("ran");
        Path monitor = monitorDirectory.resolve("monitor.sh");
        Files.writeString(monitor, "#!/bin/sh\ntouch " + marker + "\n");
        Assumptions.assumeTrue(Files.getFileStore(monitor).supportsFileAttributeView("posix"));
        Files.setPosixFilePermissions(monitor, Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE));
        TestGit.run(tempDir, "config", "core.fsmonitor", monitor.toString());

        TestGit.run(tempDir, "status", "--porcelain");
        assertThat(marker).exists();
        Files.delete(marker);

        assertThat(Workspace.unmanaged(tempDir).hasUncommittedChanges()).isFalse();
        assertThat(marker).doesNotExist();
    }

    /** A managed workspace with an initial commit, already pushed to a bare {@code remote} in the temp dir. */
    private Workspace workspaceWithRemote() throws IOException, InterruptedException {
        Workspace workspace = workspaceService.createWorkspace(TestPlatforms.USER);
        Path directory = workspace.path();
        Files.createDirectories(directory);
        initGitRepository(directory);
        Path remote = tempDir.resolve("remote");
        Files.createDirectories(remote);
        TestGit.run(remote, "init", "--bare");
        String branch = TestGit.output(directory, "branch", "--show-current");
        TestGit.run(directory, "remote", "add", "origin", remote.toAbsolutePath().toString());
        TestGit.run(directory, "push", "-u", "origin", branch);
        workspace.setAuthentication(remote.toString(),
                new HttpCredentials(null, ""), false);
        return workspace;
    }

    private void initGitRepository(Path dir) throws IOException, InterruptedException {
        TestGit.run(dir, "init");
        TestGit.run(dir, "config", "user.email", "test@example.com");
        TestGit.run(dir, "config", "user.name", "Test User");
        Files.writeString(dir.resolve("README.md"), "initial");
        TestGit.run(dir, "add", "README.md");
        TestGit.run(dir, "commit", "-m", "initial");
    }

    @Test
    void assetSourceTrailersCoverOnlyPresentAndUnchangedDownloads() throws IOException {
        Path directory = Files.createDirectories(tempDir.resolve("assets-repo"));
        Workspace workspace = Workspace.unmanaged(directory);
        Files.writeString(directory.resolve("kept.png"), "kept");
        Files.writeString(directory.resolve("changed.png"), "changed later");
        workspace.recordAssetSource("kept.png", "https://cdn.example/old.png", sha256("old"));
        workspace.recordAssetSource("kept.png", "https://cdn.example/kept.png", sha256("kept"));
        workspace.recordAssetSource("changed.png", "https://cdn.example/changed.png", sha256("original"));
        workspace.recordAssetSource("deleted.png", "https://cdn.example/deleted.png", sha256("gone"));

        String message = workspace.withAssetSourceTrailers("feat: add assets\n");

        assertThat(message).isEqualTo("feat: add assets\n\n"
                + "Asset-Source: kept.png https://cdn.example/kept.png sha256:" + sha256("kept"));
    }

    @Test
    void commitMessageIsUnchangedWithoutDownloads() {
        assertThat(Workspace.unmanaged(tempDir).withAssetSourceTrailers("fix: x")).isEqualTo("fix: x");
    }

    private static String sha256(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- resolve --------------------------------------------------------

    @Test
    void resolve_returnsTheNormalizedPathInsideTheCheckout() throws IOException {
        Path resolved = Workspace.unmanaged(tempDir).resolve("src/./main/App.java");

        assertThat(resolved).isEqualTo(tempDir.toAbsolutePath().normalize().resolve("src/main/App.java"));
    }

    @Test
    void resolve_rejectsEscapesAsIoException() {
        Workspace workspace = Workspace.unmanaged(tempDir);

        assertThatThrownBy(() -> workspace.resolve("../outside.txt"))
                .isInstanceOf(PathRejectedException.class).hasMessageContaining("traversal");
        assertThatThrownBy(() -> workspace.resolve("/etc/passwd"))
                .isInstanceOf(PathRejectedException.class).hasMessageContaining("must be relative");
        assertThatThrownBy(() -> workspace.resolve(" "))
                .isInstanceOf(PathRejectedException.class).hasMessageContaining("must not be blank");
    }

    @Test
    void resolve_rejectsGitInternalsInAnyCase() {
        Workspace workspace = Workspace.unmanaged(tempDir);

        assertThatThrownBy(() -> workspace.resolve(".git/config"))
                .isInstanceOf(PathRejectedException.class).hasMessageContaining("Access to .git internals is not allowed");
        assertThatThrownBy(() -> workspace.resolve("sub/.GIT/HEAD"))
                .isInstanceOf(PathRejectedException.class).hasMessageContaining("Access to .git internals is not allowed");
    }

    @Test
    void resolve_rejectsAPathThroughASymlinkedDirectory() throws IOException {
        Path checkout = Files.createDirectories(tempDir.resolve("checkout"));
        Path outside = Files.createDirectories(tempDir.resolve("outside"));
        Files.createSymbolicLink(checkout.resolve("linked"), outside);

        assertThatThrownBy(() -> Workspace.unmanaged(checkout).resolve("linked/secret.txt"))
                .isInstanceOf(PathRejectedException.class).hasMessageContaining("symlinked directory");
    }
}
