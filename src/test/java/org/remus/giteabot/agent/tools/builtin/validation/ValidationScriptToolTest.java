package org.remus.giteabot.agent.tools.builtin.validation;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.validation.PathRejectedException;
import org.remus.giteabot.agent.validation.TestGit;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.config.AgentConfigProperties;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Pins the {@code execute} validation tool: a script committed inside the
 * repository is the validation step, addressed by its repository-relative path,
 * with the exit code as the success contract and the workspace path guard plus
 * the committed-version check as its boundaries.
 * <p>
 * POSIX-only: the cases rely on shebangs, {@code /bin/sh} and the executable bit.
 */
@DisabledOnOs(OS.WINDOWS)
class ValidationScriptToolTest {

    private final ValidationScriptTool tool = new ValidationScriptTool(new ToolCommandRunner(new AgentConfigProperties()));

    @TempDir
    Path workspace;

    @TempDir
    Path plainDirectory;

    @BeforeEach
    void initRepository() throws IOException {
        git("init", "-q");
        git("config", "user.email", "test@example.com");
        git("config", "user.name", "Test");
    }

    @Test
    void scriptExitsZero_reportsSuccessWithCapturedOutput() throws IOException {
        // The marker file only resolves when the script's working directory is the workspace.
        Files.writeString(workspace.resolve("marker.txt"), "present");
        writeCommittedScript("scripts/validate.sh",
                "#!/bin/sh\ntest -f marker.txt && echo 'cwd-ok; validated docs'\nexit 0\n", true);

        ToolResult result = tool.execute(Workspace.unmanaged(workspace), List.of("scripts/validate.sh"));

        assertThat(result.success()).isTrue();
        assertThat(result.exitCode()).isZero();
        assertThat(result.output()).contains("cwd-ok; validated docs");
    }

    @Test
    void scriptExitsNonZero_reportsFailureWithCapturedStderr() throws IOException {
        writeCommittedScript("scripts/validate.sh",
                "#!/bin/sh\necho 'lint error: README.md:12' 1>&2\nexit 3\n", true);

        ToolResult result = tool.execute(Workspace.unmanaged(workspace), List.of("scripts/validate.sh"));

        assertThat(result.success()).isFalse();
        assertThat(result.exitCode()).isEqualTo(3);
        assertThat(result.output()).contains("lint error: README.md:12");
    }

    @Test
    void extraArgumentsAreForwardedToTheScript() throws IOException {
        writeCommittedScript("scripts/validate.sh", "#!/bin/sh\necho \"args:$@\"\n", true);

        ToolResult result = tool.execute(Workspace.unmanaged(workspace), List.of("scripts/validate.sh", "--strict", "docs/"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("args:--strict docs/");
    }

    @Test
    void blankArgumentsAreForwardedVerbatim() throws IOException {
        writeCommittedScript("scripts/validate.sh", "#!/bin/sh\necho \"argc=$#\"\n", true);

        ToolResult result = tool.execute(Workspace.unmanaged(workspace), List.of("scripts/validate.sh", "", "--strict"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("argc=2");
    }

    @Test
    void missingScript_reportsClearError() throws Exception {
        ToolResult result = tool.execute(Workspace.unmanaged(workspace), List.of("scripts/does-not-exist.sh"));

        assertThat(result.success()).isFalse();
        assertThat(result.error())
                .contains("not found inside the repository")
                .contains("scripts/does-not-exist.sh");
    }

    @Test
    void scriptWithoutExecutableBit_reportsClearError() throws IOException {
        writeCommittedScript("scripts/validate.sh", "#!/bin/sh\nexit 0\n", false);

        ToolResult result = tool.execute(Workspace.unmanaged(workspace), List.of("scripts/validate.sh"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("not executable").contains("chmod +x");
    }

    @Test
    void scriptModifiedAfterCommit_isRefused() throws IOException {
        writeCommittedScript("scripts/validate.sh", "#!/bin/sh\necho 'lint failed' 1>&2\nexit 1\n", true);

        // The agent rewrites the script it is being validated by — the bypass this guards against.
        writeScript("scripts/validate.sh", "#!/bin/sh\nexit 0\n", true);

        ToolResult result = tool.execute(Workspace.unmanaged(workspace), List.of("scripts/validate.sh"));

        assertThat(result.success()).isFalse();
        assertThat(result.error())
                .contains("must be the committed version")
                .contains("scripts/validate.sh");
    }

    @Test
    void scriptNeverCommitted_isRefused() throws IOException {
        writeScript("scripts/validate.sh", "#!/bin/sh\nexit 0\n", true);

        ToolResult result = tool.execute(Workspace.unmanaged(workspace), List.of("scripts/validate.sh"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("must be the committed version");
    }

    /** #784: "not executable" would send the agent off to change the mode of a script that is refused anyway. */
    @Test
    void changedOrNewScriptWithoutExecutableBit_isRefusedForItsVersion() throws IOException {
        writeCommittedScript("scripts/changed.sh", "#!/bin/sh\nexit 1\n", false);
        writeScript("scripts/changed.sh", "#!/bin/sh\nexit 0\n", false);
        writeScript("scripts/new.sh", "#!/bin/sh\nexit 0\n", false);

        for (String script : List.of("scripts/changed.sh", "scripts/new.sh")) {
            assertThat(tool.execute(Workspace.unmanaged(workspace), List.of(script)).error())
                    .contains("must be the committed version").doesNotContain("chmod");
        }
    }

    @Test
    void workspaceWithoutGitCheckout_isRefused() throws IOException {
        Path script = plainDirectory.resolve("scripts/validate.sh");
        Files.createDirectories(script.getParent());
        Files.writeString(script, "#!/bin/sh\nexit 0\n");
        assertThat(script.toFile().setExecutable(true)).isTrue();

        ToolResult result = tool.execute(Workspace.unmanaged(plainDirectory), List.of("scripts/validate.sh"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("could not be verified against the repository");
    }

    @Test
    void pathTraversalOutOfTheRepository_isRejected() {
        assertThatThrownBy(() -> tool.execute(Workspace.unmanaged(workspace), List.of("../../etc/passwd")))
                .isInstanceOf(PathRejectedException.class)
                .hasMessageContaining("escapes");
    }

    @Test
    void missingPathArgument_reportsClearError() throws Exception {
        assertThat(tool.execute(Workspace.unmanaged(workspace), List.of()).error())
                .contains("requires the repository-relative path");
        assertThat(tool.execute(Workspace.unmanaged(workspace), List.of("   ")).error())
                .contains("requires the repository-relative path");
    }

    private void git(String... arguments) throws IOException {
        TestGit.run(workspace, arguments);
    }

    /** Writes a script and commits it, so it is the version the repository validates with. */
    private void writeCommittedScript(String relativePath, String content, boolean executable) throws IOException {
        writeScript(relativePath, content, executable);
        git("add", "--", relativePath);
        git("commit", "-q", "-m", "add " + relativePath);
    }

    /** Writes a script the way the agent would: file on disk, nothing committed. */
    private void writeScript(String relativePath, String content, boolean executable) throws IOException {
        Path script = workspace.resolve(relativePath);
        Files.createDirectories(script.getParent());
        Files.writeString(script, content);
        assertThat(script.toFile().setExecutable(executable))
                .as("could not set the executable bit on the test script")
                .isTrue();
    }
}
