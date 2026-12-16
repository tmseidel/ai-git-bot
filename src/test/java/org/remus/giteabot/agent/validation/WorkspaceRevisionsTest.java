package org.remus.giteabot.agent.validation;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.validation.model.WorkspaceResult;
import org.remus.giteabot.repository.RepositoryPlatform;
import org.remus.giteabot.repository.model.HttpCredentials;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A shallow pull-request checkout prepared by the real {@link WorkspaceService} from a bare
 * "origin": an earlier commit of the branch is fetched on demand and diffed against the head.
 */
class WorkspaceRevisionsTest {

    @TempDir
    Path tmp;

    private Path seed;
    private String first;
    private Workspace workspace;

    @BeforeEach
    void setUp() throws IOException {
        Path origin = Files.createDirectories(tmp.resolve("origin.git"));
        TestGit.run(origin, "init", "--bare", "-q");
        // Local upload-pack only serves unadvertised commits when allowed to.
        TestGit.run(origin, "config", "uploadpack.allowAnySHA1InWant", "true");
        seed = Files.createDirectories(tmp.resolve("seed"));
        TestGit.run(seed, "init", "-q");
        TestGit.run(seed, "config", "user.email", "dev@example.com");
        TestGit.run(seed, "config", "user.name", "Dev");
        TestGit.run(seed, "checkout", "-q", "-b", "feature");
        Files.writeString(seed.resolve("App.java"), "one\ntwo\nthree\nfour\n");
        commit("first");
        first = TestGit.output(seed, "rev-parse", "HEAD");
        Files.writeString(seed.resolve("App.java"), "one\nTWO\nthree\nfour\nfive\n");
        commit("second");
        TestGit.run(seed, "remote", "add", "origin", origin.toString());
        TestGit.run(seed, "push", "-q", "origin", "feature");

        RepositoryPlatform platform = mock(RepositoryPlatform.class);
        when(platform.getRepositoryRemote(any(), any())).thenReturn(origin.toUri().toString());
        when(platform.getCredentials()).thenReturn(new HttpCredentials(null, "token"));
        WorkspaceResult result = new WorkspaceService(tmp.resolve("workspaces").toString(), 60)
                .prepareWorkspace(platform, "acme", "web", "feature", null);
        assertThat(result.success()).as(String.valueOf(result.error())).isTrue();
        workspace = result.workspace();
    }

    private void commit(String message) throws IOException {
        TestGit.run(seed, "add", "-A");
        TestGit.run(seed, "commit", "-q", "-m", message);
    }

    @Test
    void anEarlierCommitMissingFromTheShallowCheckoutIsFetchedAndDiffed() {
        WorkspaceRevisions revisions = new WorkspaceRevisions(workspace, 60);

        assertThat(revisions.ensureCommit(first)).isTrue();
        assertThat(revisions.diffSince(first, 0)).contains("+++ b/App.java")
                .contains("@@ -2 +2 @@").contains("+TWO").contains("@@ -4,0 +5 @@");
        assertThat(revisions.diffSince(first, 3)).contains(" three");
    }

    @Test
    void anUnknownOrMalformedCommitIsNotAvailable() {
        WorkspaceRevisions revisions = new WorkspaceRevisions(workspace, 60);

        assertThat(revisions.ensureCommit("0123456789abcdef0123456789abcdef01234567")).isFalse();
        assertThat(revisions.ensureCommit("HEAD; rm -rf /")).isFalse();
        assertThat(revisions.ensureCommit(null)).isFalse();
        assertThat(revisions.diffSince("--output=/tmp/x", 0)).isNull();
    }
}
