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

/** Focused tests of {@link CatTool}. */
class CatToolTest {

    private final CatTool tool = new CatTool();

    @TempDir
    Path tempDir;

    @Test
    void readsRequestedRangeWithLineNumbers() throws IOException {
        Path file = tempDir.resolve("src/Main.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                line 1
                line 2
                line 3
                """);

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("src/Main.java", "2", "3"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("2 | line 2");
        assertThat(result.output()).contains("3 | line 3");
        assertThat(result.output()).doesNotContain("1 | line 1");
    }

    @Test
    void treatsABlankSlotAsAnUnsuppliedLineArgument() throws IOException {
        Path file = tempDir.resolve("src/Main.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                line 1
                line 2
                line 3
                """);

        // {"path": …, "endLine": 3} arrives with the startLine slot blank rather than shifted into it.
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("src/Main.java", "", "3"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("1 | line 1").contains("3 | line 3");
    }

    @Test
    void pathTraversal_isRejected() {
        assertThatThrownBy(() -> tool.execute(Workspace.unmanaged(tempDir), List.of("../outside.txt")))
                .isInstanceOf(PathRejectedException.class)
                .hasMessageContaining("traversal");
    }

}
