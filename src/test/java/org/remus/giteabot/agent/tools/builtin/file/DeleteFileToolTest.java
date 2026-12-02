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

/** Focused tests of {@link DeleteFileTool}. */
class DeleteFileToolTest {

    private final DeleteFileTool tool = new DeleteFileTool();

    @TempDir
    Path tempDir;

    @Test
    void removesFile() throws IOException {
        Path target = tempDir.resolve("ToDelete.java");
        Files.writeString(target, "delete me");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("ToDelete.java"));

        assertThat(result.success()).isTrue();
        assertThat(Files.exists(target)).isFalse();
    }

    @Test
    void nonexistent_returnsFailure() throws Exception {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("DoesNotExist.java"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("did not exist");
    }
}
