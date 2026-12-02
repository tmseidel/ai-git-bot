package org.remus.giteabot.agent.tools.builtin.file;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Focused tests of {@link MkdirTool}. */
class MkdirToolTest {

    private final MkdirTool tool = new MkdirTool();

    @TempDir
    Path tempDir;

    @Test
    void createsDirectory() throws Exception {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("new/nested/dir"));

        assertThat(result.success()).isTrue();
        assertThat(Files.isDirectory(tempDir.resolve("new/nested/dir"))).isTrue();
    }

    @Test
    void existingDirectory_returnsFailure() throws IOException {
        Files.createDirectories(tempDir.resolve("existing"));

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("existing"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("already exists");
    }
}
