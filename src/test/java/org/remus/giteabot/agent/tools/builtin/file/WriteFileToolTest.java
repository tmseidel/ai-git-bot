package org.remus.giteabot.agent.tools.builtin.file;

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

/** Focused tests of {@link WriteFileTool}. */
class WriteFileToolTest {

    private final WriteFileTool tool = new WriteFileTool();

    @TempDir
    Path tempDir;

    @Test
    void createsFileWithContent() throws IOException {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("src/main/Foo.java", "public class Foo {}"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("src/main/Foo.java");
        assertThat(Files.readString(tempDir.resolve("src/main/Foo.java"))).isEqualTo("public class Foo {}");
    }

    @Test
    void overwritesExistingFile() throws IOException {
        Path target = tempDir.resolve("Existing.java");
        Files.writeString(target, "old content");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("Existing.java", "new content"));

        assertThat(result.success()).isTrue();
        assertThat(Files.readString(target)).isEqualTo("new content");
    }

    @Test
    void sameContent_returnsFailure() throws IOException {
        Path target = tempDir.resolve("Existing.java");
        Files.writeString(target, "same content");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("Existing.java", "same content"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("would not change file");
    }

    @Test
    void pathTraversal_isRejected() {
        assertThatThrownBy(() -> tool.execute(Workspace.unmanaged(tempDir), List.of("../../etc/passwd", "evil content")))
                .isInstanceOf(PathRejectedException.class)
                .hasMessageContaining("escapes");
    }
}
