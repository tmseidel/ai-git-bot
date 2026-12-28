package org.remus.giteabot.agent.tools.builtin.file;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.remus.giteabot.agent.tools.model.ToolResult;
import org.remus.giteabot.agent.validation.PathRejectedException;
import org.remus.giteabot.agent.validation.Workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Focused tests of {@link MoveFileTool}. */
class MoveFileToolTest {

    private final MoveFileTool tool = new MoveFileTool();

    @TempDir
    Path tempDir;

    private Path root;

    @BeforeEach
    void createWorkspace() throws IOException {
        root = Files.createDirectory(tempDir.resolve("workspace"));
    }

    @Test
    void movesFileByteIdenticalAndCreatesParents() throws IOException {
        byte[] content = {0, (byte) 0xFF, '\r', '\n', 42};
        Files.write(root.resolve("logo.bin"), content);

        ToolResult result = move("logo.bin", "assets/images/logo.bin");

        assertThat(result.success()).isTrue();
        assertThat(root.resolve("logo.bin")).doesNotExist();
        assertThat(root.resolve("assets/images/logo.bin")).hasBinaryContent(content);
    }

    @Test
    void movesDirectoryWithNestedContent() throws IOException {
        write("backend/api/Api.cs", "api");
        write("backend/api/models/User.cs", "user");

        ToolResult result = move("backend/api", "frontend/web-host/api");

        assertThat(result.success()).isTrue();
        assertThat(root.resolve("backend/api")).doesNotExist();
        assertThat(root.resolve("frontend/web-host/api/Api.cs")).hasContent("api");
        assertThat(root.resolve("frontend/web-host/api/models/User.cs")).hasContent("user");
    }

    @Test
    void existingFileIsNotOverwritten() throws IOException {
        write("a.txt", "a");
        write("b.txt", "b");

        ToolResult result = move("a.txt", "b.txt");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("destination already exists: b.txt");
        assertThat(root.resolve("a.txt")).hasContent("a");
        assertThat(root.resolve("b.txt")).hasContent("b");
    }

    @Test
    void existingDirectoryIsNotMergedInto() throws IOException {
        write("a.txt", "a");
        Files.createDirectory(root.resolve("docs"));

        ToolResult result = move("a.txt", "docs");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("including the file or directory name");
        assertThat(root.resolve("a.txt")).exists();
    }

    @Test
    void directoryReplacesAnEmptyDestinationDirectory() throws IOException {
        write("backend/api/Api.cs", "api");
        Files.createDirectories(root.resolve("web-host/api"));

        ToolResult result = move("backend/api", "web-host/api");

        assertThat(result.success()).isTrue();
        assertThat(root.resolve("backend/api")).doesNotExist();
        assertThat(root.resolve("web-host/api/Api.cs")).hasContent("api");
    }

    @Test
    void directoryIsNotMergedIntoANonEmptyDirectory() throws IOException {
        write("backend/api/Api.cs", "api");
        write("web-host/api/Other.cs", "other");

        ToolResult result = move("backend/api", "web-host/api");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("destination already exists");
        assertThat(root.resolve("backend/api/Api.cs")).hasContent("api");
        assertThat(root.resolve("web-host/api/Other.cs")).hasContent("other");
    }

    @Test
    void emptyDirectoryCannotMoveOntoItselfOrIntoItself() throws IOException {
        Files.createDirectories(root.resolve("empty/child"));

        assertThat(move("empty/child", "empty/child").success()).isFalse();
        assertThat(move("empty", "empty/child").success()).isFalse();
        assertThat(root.resolve("empty/child")).isDirectory();
    }

    @Test
    void directoryCannotMoveIntoItself() throws IOException {
        write("src/A.java", "a");

        ToolResult result = move("src", "src/main/java");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("into itself");
        assertThat(root.resolve("src/main")).doesNotExist();
    }

    @Test
    void repositoryRootCannotBeMoved() throws IOException {
        assertThat(move(".", "sub").error()).contains("repository root");
    }

    @Test
    void missingSourceIsReportedAndCreatesNothing() throws IOException {
        ToolResult result = move("missing.txt", "new/missing.txt");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("source not found: missing.txt");
        assertThat(root.resolve("new")).doesNotExist();
    }

    @Test
    void missingArgumentIsReported() throws IOException {
        assertThat(tool.execute(Workspace.unmanaged(root), List.of("a.txt")).error())
                .contains("<source> <destination>");
    }

    @ParameterizedTest
    @CsvSource({"a.txt,../a.txt", "../a.txt,b.txt", "a.txt,/tmp/a.txt", "/etc/hosts,hosts",
            "a.txt,.git/hooks/pre-commit", ".git/config,config"})
    void pathsOutsideTheWorkspaceOrInsideGitAreRejected(String source, String destination) throws IOException {
        write("a.txt", "a");

        assertThatThrownBy(() -> move(source, destination)).isInstanceOf(PathRejectedException.class);
        assertThat(root.resolve("a.txt")).exists();
    }

    @Test
    void symlinkedDirectoryCannotBeUsedToEscape() throws IOException {
        Path outside = Files.createDirectory(tempDir.resolve("outside"));
        Files.writeString(outside.resolve("secret.txt"), "secret");
        Files.createSymbolicLink(root.resolve("link"), outside);
        write("a.txt", "a");

        assertThatThrownBy(() -> move("a.txt", "link/a.txt")).isInstanceOf(PathRejectedException.class);
        assertThatThrownBy(() -> move("link/secret.txt", "secret.txt")).isInstanceOf(PathRejectedException.class);
        assertThat(outside.resolve("secret.txt")).exists();
    }

    private ToolResult move(String source, String destination) throws IOException {
        return tool.execute(Workspace.unmanaged(root), List.of(source, destination));
    }

    private void write(String path, String content) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
