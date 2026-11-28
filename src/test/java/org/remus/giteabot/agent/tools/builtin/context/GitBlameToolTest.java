package org.remus.giteabot.agent.tools.builtin.context;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.validation.PathRejectedException;
import org.remus.giteabot.agent.validation.ToolResult;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.config.AgentConfigProperties;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Focused tests of {@link GitBlameTool}. */
class GitBlameToolTest {

    private final GitBlameTool tool = new GitBlameTool(new ToolCommandRunner(new AgentConfigProperties()));

    @TempDir
    Path tempDir;

    @Test
    void blamesTheWholeFileOrTheRequestedLines() throws Exception {
        git("init", "-q");
        Files.writeString(tempDir.resolve("file.txt"), "one\ntwo\nthree\n");
        git("add", "file.txt");
        git("-c", "user.name=alice", "-c", "user.email=alice@example.com", "commit", "-q", "-m", "add");

        ToolResult whole = tool.execute(Workspace.unmanaged(tempDir), List.of("file.txt"));
        ToolResult range = tool.execute(Workspace.unmanaged(tempDir), List.of("file.txt", "2", "2"));

        assertThat(whole.success()).isTrue();
        assertThat(whole.output().lines()).hasSize(3).allSatisfy(line -> assertThat(line).contains("alice"));
        assertThat(range.output().lines()).singleElement().satisfies(line -> assertThat(line).contains("two"));
    }

    @Test
    void missingPath_reportsWhatItNeeds() throws Exception {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of());

        assertThat(result.success()).isFalse();
        assertThat(result.error()).isEqualTo("git-blame requires a file path");
    }

    @Test
    void pathTraversal_isRejectedBeforeGitRuns() {
        assertThatThrownBy(() -> tool.execute(Workspace.unmanaged(tempDir), List.of("../outside.txt")))
                .isInstanceOf(PathRejectedException.class)
                .hasMessageContaining("traversal");
    }

    private void git(String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(tempDir.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        assertThat(process.waitFor()).as(output).isZero();
    }
}
