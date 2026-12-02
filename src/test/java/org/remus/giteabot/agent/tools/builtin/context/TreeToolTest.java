package org.remus.giteabot.agent.tools.builtin.context;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.validation.PathRejectedException;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Focused tests of {@link TreeTool}. */
class TreeToolTest {

    private final TreeTool tool = new TreeTool();

    @TempDir
    Path tempDir;

    @Test
    void listsDirectoriesWithTrailingSlashAndIndentsByDepth() throws IOException {
        Files.createDirectories(tempDir.resolve("src/main"));
        Files.writeString(tempDir.resolve("src/main/App.java"), "class App {}");
        Files.writeString(tempDir.resolve("README.md"), "readme");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("src", "3"));

        assertThat(result.success()).isTrue();
        // the first line is the requested directory itself
        assertThat(result.output().lines()).hasSize(3).endsWith("main/", "  App.java");
    }

    @Test
    void aSingleNumberIsTheDepthOfTheWholeWorkspace() throws IOException {
        Files.createDirectories(tempDir.resolve("a/b"));
        Files.writeString(tempDir.resolve("a/b/Deep.txt"), "x");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("1"));

        assertThat(result.output()).contains("a/").doesNotContain("b/").doesNotContain("Deep.txt");
    }

    @Test
    void depthIsClampedToTheMaximum() throws IOException {
        Path deep = tempDir.resolve("1/2/3/4/5/6/7");
        Files.createDirectories(deep);
        Files.writeString(deep.resolve("Bottom.txt"), "x");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of(".", "99"));

        assertThat(result.output()).contains("6/").doesNotContain("7/").doesNotContain("Bottom.txt");
    }

    @Test
    void hidesGitInternals() throws IOException {
        Files.createDirectories(tempDir.resolve(".git"));
        Files.writeString(tempDir.resolve(".git/HEAD"), "ref: refs/heads/main");
        Files.writeString(tempDir.resolve("App.java"), "class App {}");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of());

        assertThat(result.output()).contains("App.java").doesNotContain(".git");
    }

    @Test
    void skipsLeafSymlinks() throws IOException {
        Path workspace = tempDir.resolve("workspace");
        Path outside = tempDir.resolve("outside");
        Files.createDirectories(workspace);
        Files.createDirectories(outside);
        Files.writeString(outside.resolve("secret.txt"), "host-only-secret");
        Files.createSymbolicLink(workspace.resolve("linked-secret.txt"), outside.resolve("secret.txt"));

        ToolResult result = tool.execute(Workspace.unmanaged(workspace), List.of(".", "1"));

        assertThat(result.output()).doesNotContain("linked-secret.txt");
    }

    @Test
    void missingPath_isReportedAsNotFound() throws Exception {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("nope"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).isEqualTo("Path not found: nope");
    }

    @Test
    void pathTraversal_isRejected() {
        assertThatThrownBy(() -> tool.execute(Workspace.unmanaged(tempDir), List.of("../outside")))
                .isInstanceOf(PathRejectedException.class)
                .hasMessageContaining("traversal");
    }
}
