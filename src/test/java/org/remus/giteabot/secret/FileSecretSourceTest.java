package org.remus.giteabot.secret;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.remus.giteabot.agent.validation.WorkspaceProperties;
import org.remus.giteabot.prworkflow.e2e.workspace.E2eWorkspaceProperties;
import org.springframework.boot.env.ConfigTreePropertySource;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.core.io.FileSystemResource;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests for {@link FileSecretSource}.
 * <p>
 * Every test works below its own temporary directory, which lies in {@code java.io.tmpdir} and
 * would therefore be denied by {@link FileSecretSource#defaultDeniedPaths}. The tests hence pass
 * the deny list explicitly; the default deny list is tested on its own.
 */
@EnabledOnOs({OS.LINUX, OS.MAC})
class FileSecretSourceTest {

    @TempDir
    Path tmp;

    private Path secrets;
    private Path denied;
    private Path outside;

    @BeforeEach
    void setUp() throws IOException {
        secrets = Files.createDirectory(tmp.resolve("secrets"));
        denied = Files.createDirectory(tmp.resolve("denied"));
        outside = Files.createDirectory(tmp.resolve("outside"));
    }

    // ---------- Resolving ----------

    @Test
    void testResolveReturnsTheContentOfAWhitelistedFile() throws IOException {
        Path token = write(secrets.resolve("token"), "s3cr3t\n");

        Optional<SecretValue> resolved = source(secrets).resolve(token.toString());

        assertThat(resolved).isPresent();
        // stripping the trailing newline is up to SecretTemplate, the source returns the file as it is
        assertThat(resolved.get().value()).isEqualTo("s3cr3t\n");
        assertThat(resolved.get().sourceType()).isEqualTo("file");
        assertThat(resolved.get().key()).isEqualTo(token.toString());
    }

    @Test
    void testResolveReadsFilesInSubdirectories() throws IOException {
        Path token = write(secrets.resolve("github/token"), "nested");

        assertThat(source(secrets).resolve(token.toString())).map(SecretValue::value).contains("nested");
    }

    @Test
    void testWhitelistIsEmptyByDefault() throws IOException {
        Path token = write(outside.resolve("token"), "nope");

        assertThat(new FileSecretSource(new SecretProperties(), List.of()).resolve(token.toString())).isEmpty();
    }

    @Test
    void testResolveReturnsEmptyForAMissingWhitelistedFile() {
        assertThat(source(secrets).resolve(secrets.resolve("missing").toString())).isEmpty();
    }

    @Test
    void testWhitelistIsAPathPrefixNotAStringPrefix() throws IOException {
        // /tmp/x/secrets must not whitelist /tmp/x/secrets-other
        Path token = write(tmp.resolve("secrets-other/token"), "nope");

        assertThat(source(secrets).resolve(token.toString())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"  %s  ", "%s/"})
    void testWhitelistEntriesAreTrimmedAndNormalized(String entry) throws IOException {
        Path token = write(secrets.resolve("token"), "found");

        assertThat(source(List.of(entry.formatted(secrets))).resolve(token.toString())).isPresent();
    }

    @Test
    void testBlankAndNullWhitelistEntriesAreIgnored() throws IOException {
        Path token = write(secrets.resolve("token"), "nope");

        assertThat(source(Arrays.asList("", "   ", null)).resolve(token.toString())).isEmpty();
    }

    // ---------- Invalid keys ----------

    @Test
    void testResolveRejectsNullKey() {
        assertThatThrownBy(() -> source(secrets).resolve(null))
                .isInstanceOf(KeyResolveException.class)
                .hasMessage("Key should not be empty.");
    }

    @ParameterizedTest(name = "''{0}'' is rejected as a relative path")
    @ValueSource(strings = {"", "token", "secrets/token", "./token"})
    void testResolveRejectsRelativePaths(String key) {
        assertThatThrownBy(() -> source(secrets).resolve(key))
                .isInstanceOf(KeyResolveException.class)
                .hasMessageContaining("must be absolute");
    }

    @Test
    void testResolveRejectsParentSegments() throws IOException {
        write(secrets.resolve("token"), "nope");

        // even though it would normalize to a whitelisted file
        assertThatThrownBy(() -> source(secrets).resolve(secrets + "/sub/../token"))
                .isInstanceOf(KeyResolveException.class)
                .hasMessageContaining("..");
    }

    @Test
    void testResolveRejectsNulCharacter() {
        assertThatThrownBy(() -> source(secrets).resolve(secrets + "/tok\0en"))
                .isInstanceOf(KeyResolveException.class)
                .hasMessageContaining("not a valid file path");
    }

    @Test
    void testResolveRejectsADirectory() throws IOException {
        Path directory = Files.createDirectory(secrets.resolve("dir"));

        assertThatThrownBy(() -> source(secrets).resolve(directory.toString()))
                .isInstanceOf(KeyResolveException.class)
                .hasMessageContaining("not a regular file");
    }

    @Test
    void testResolveReturnsEmptyForTheWhitelistedDirectoryItself() {
        // the directory is not *inside* itself, so this is simply not readable
        assertThat(source(secrets).resolve(secrets.toString())).isEmpty();
    }

    @Test
    void testResolveRejectsFilesAboveTheSizeLimit() throws IOException {
        Path big = secrets.resolve("big");
        Files.write(big, new byte[FileSecretSource.MAX_FILE_SIZE + 1]);

        assertThatThrownBy(() -> source(secrets).resolve(big.toString()))
                .isInstanceOf(KeyResolveException.class)
                .hasMessageContaining("larger than");
    }

    @Test
    void testResolveAcceptsAFileOfExactlyTheSizeLimit() throws IOException {
        Path limit = secrets.resolve("limit");
        Files.write(limit, "a".repeat(FileSecretSource.MAX_FILE_SIZE).getBytes(StandardCharsets.UTF_8));

        assertThat(source(secrets).resolve(limit.toString())).isPresent();
    }

    @Test
    void testResolveRejectsBinaryContentWithoutQuotingIt() throws IOException {
        Path binary = secrets.resolve("binary");
        Files.write(binary, new byte[]{(byte) 0xC3, (byte) 0x28});

        assertThatThrownBy(() -> source(secrets).resolve(binary.toString()))
                .isInstanceOf(KeyResolveException.class)
                .hasMessageContaining("not UTF-8")
                .hasNoCause();
    }

    // ---------- Symlinks ----------

    @Test
    void testResolveFollowsLinksThatStayInsideTheWhitelist() throws IOException {
        // the layout Kubernetes uses for secret volumes: token -> ..data/token, ..data -> ..2026_12_19
        Path version = Files.createDirectory(secrets.resolve("..2026_12_19"));
        write(version.resolve("token"), "k8s");
        Files.createSymbolicLink(secrets.resolve("..data"), version.getFileName());
        Files.createSymbolicLink(secrets.resolve("token"), Path.of("..data/token"));

        assertThat(source(secrets).resolve(secrets.resolve("token").toString()))
                .map(SecretValue::value).contains("k8s");
    }

    @Test
    void testResolveRejectsLinksLeavingTheWhitelist() throws IOException {
        Path target = write(outside.resolve("token"), "nope");
        Path link = Files.createSymbolicLink(secrets.resolve("token"), target);

        assertThatThrownBy(() -> source(secrets).resolve(link.toString()))
                .isInstanceOf(KeyResolveException.class)
                .hasMessageContaining("outside the whitelisted directories");
    }

    @Test
    void testResolveRejectsLinksIntoADeniedLocation() throws IOException {
        Path target = write(denied.resolve("token"), "nope");
        Path link = Files.createSymbolicLink(secrets.resolve("token"), target);

        // denied wins even if the target's directory is whitelisted too
        FileSecretSource source = source(secrets, tmp);

        assertThatThrownBy(() -> source.resolve(link.toString()))
                .isInstanceOf(KeyResolveException.class)
                .hasMessageContaining("never readable");
    }

    @Test
    void testWhitelistedDirectoryMayBecomeALinkAfterStartup() throws IOException {
        Path mounted = tmp.resolve("mounted");
        FileSecretSource source = source(mounted);

        write(outside.resolve("token"), "mounted-later");
        Files.createSymbolicLink(mounted, outside);

        // referenced through the link and through the real directory alike
        assertThat(source.resolve(mounted.resolve("token").toString())).map(SecretValue::value).contains("mounted-later");
        assertThat(source.resolve(outside.resolve("token").toString())).map(SecretValue::value).contains("mounted-later");
    }

    @Test
    void testDeniedLocationThatBecomesALinkAfterStartupStaysDenied() throws IOException {
        Path laterDenied = tmp.resolve("workspaces");
        FileSecretSource source = new FileSecretSource(properties(List.of(secrets.toString())), List.of(laterDenied));

        Path real = Files.createDirectory(secrets.resolve("workspaces-data"));
        write(real.resolve("credentials"), "clone-token");
        Files.createSymbolicLink(laterDenied, real);

        assertThatThrownBy(() -> source.resolve(real.resolve("credentials").toString()))
                .isInstanceOf(KeyResolveException.class);
    }

    // ---------- Denied locations ----------

    @Test
    void testResolveRejectsDeniedFilesEvenInsideAWhitelistedParent() throws IOException {
        Path token = write(denied.resolve("token"), "nope");

        // whitelisting a parent of a denied location is allowed, the location itself stays unreadable
        FileSecretSource source = source(tmp);

        assertThatThrownBy(() -> source.resolve(token.toString()))
                .isInstanceOf(KeyResolveException.class)
                .hasMessageContaining(token.toString())
                .hasMessageContaining("never readable");
    }

    @Test
    void testResolveRejectsDeniedFilesThatAreNotWhitelistedEither() {
        // fail loudly instead of silently sending the literal reference
        assertThatThrownBy(() -> source(secrets).resolve(denied.resolve("token").toString()))
                .isInstanceOf(KeyResolveException.class)
                .hasMessageContaining("never readable");
    }

    @Test
    void testDeniedLocationReachedThroughALinkedWhitelistIsRejected() throws IOException {
        Path token = write(denied.resolve("token"), "nope");
        Path link = Files.createSymbolicLink(tmp.resolve("alias"), denied);

        // whitelisting /tmp/x/alias is really whitelisting the denied directory
        assertThatThrownBy(() -> source(link))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(link.toString());
        assertThat(token).exists();
    }

    @Test
    void testRootIsIgnoredAsADeniedPath() throws IOException {
        // user.dir or user.home being "/" (a service without either) must not deny everything
        Path token = write(secrets.resolve("token"), "root");

        FileSecretSource source = new FileSecretSource(properties(List.of(secrets.toString())), List.of(Path.of("/")));

        assertThat(source.resolve(token.toString())).isPresent();
    }

    @ParameterizedTest(name = "''{0}'' is never readable")
    @ValueSource(strings = {"/proc/self/environ", "/var/run/secrets/kubernetes.io/serviceaccount/token"})
    void testFixedDeniedPathsAreRejected(String key) {
        FileSecretSource source = new FileSecretSource(properties(List.of(secrets.toString())),
                defaultDeniedPaths(new MockEnvironment()));

        assertThatThrownBy(() -> source.resolve(key))
                .isInstanceOf(KeyResolveException.class)
                .hasMessageContaining("never readable");
    }

    @Test
    void testOrdinaryDockerSecretsAreNotDenied() {
        List<Path> deniedPaths = defaultDeniedPaths(new MockEnvironment());

        assertThat(deniedPaths).noneMatch(path -> Path.of("/run/secrets/github_token").startsWith(path));
    }

    // ---------- Default deny list ----------

    @Test
    void testDefaultDeniedPathsCoverTheInstallation() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("java.io.tmpdir", "/var/tmp/bot")
                .withProperty("user.home", "/home/appuser")
                .withProperty("user.dir", "/app");
        WorkspaceProperties workspaces = new WorkspaceProperties();
        workspaces.setDir("/srv/workspaces");
        E2eWorkspaceProperties e2eWorkspaces = new E2eWorkspaceProperties();
        e2eWorkspaces.setWorkspaceRoot("/srv/e2e");

        assertThat(FileSecretSource.defaultDeniedPaths(environment, workspaces, e2eWorkspaces)).contains(
                Path.of("/proc"), Path.of("/var/tmp/bot"), Path.of("/home/appuser"), Path.of("/app"),
                Path.of("/srv/workspaces"), Path.of("/srv/e2e"));
    }

    @Test
    void testDefaultDeniedPathsCoverTheDirectoriesOfLoadedConfigFiles() throws IOException {
        // what Spring loads for spring.config.location=/.../config/application.properties
        Path configFile = write(tmp.resolve("config/application.properties"), "spring.datasource.password=secret");
        MockEnvironment environment = new MockEnvironment();
        new PropertiesPropertySourceLoader().load("config", new FileSystemResource(configFile))
                .forEach(environment.getPropertySources()::addLast);

        assertThat(defaultDeniedPaths(environment)).contains(configFile.getParent());
    }

    @Test
    void testDefaultDeniedPathsCoverLoadedConfigTrees() throws IOException {
        Path tree = Files.createDirectory(tmp.resolve("tree"));
        write(tree.resolve("spring.datasource.password"), "secret");
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addLast(new ConfigTreePropertySource("tree", tree));

        assertThat(defaultDeniedPaths(environment)).contains(tree);
    }

    // ---------- Whitelist validation at startup ----------

    @ParameterizedTest(name = "whitelisting ''{0}'' prevents the application from starting")
    @ValueSource(strings = {"/", "relative/dir", "secrets", "/run/../etc", "/run/secrets/.."})
    void testConstructorRejectsInvalidWhitelistEntries(String entry) {
        assertThatThrownBy(() -> source(List.of(entry)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("giteabot.secret.file.whitelisted-paths")
                .hasMessageContaining(entry);
    }

    @Test
    void testConstructorRejectsWhitelistedDeniedLocations() {
        Path inside = denied.resolve("sub");

        assertThatThrownBy(() -> source(secrets, denied, inside))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("giteabot.secret.file.whitelisted-paths")
                .hasMessageContaining(denied.toString())
                .hasMessageContaining(inside.toString())
                .hasMessageNotContaining(secrets.toString());
    }

    private static List<Path> defaultDeniedPaths(MockEnvironment environment) {
        return FileSecretSource.defaultDeniedPaths(environment, new WorkspaceProperties(), new E2eWorkspaceProperties());
    }

    private FileSecretSource source(Path... whitelist) {
        return source(Arrays.stream(whitelist).map(Path::toString).toList());
    }

    private FileSecretSource source(List<String> whitelist) {
        return new FileSecretSource(properties(whitelist), List.of(denied));
    }

    private static SecretProperties properties(List<String> whitelist) {
        SecretProperties properties = new SecretProperties();
        properties.getFile().setWhitelistedPaths(whitelist);
        return properties;
    }

    private static Path write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        return Files.writeString(file, content);
    }
}
