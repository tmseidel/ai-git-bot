package org.remus.giteabot.agent.tools.builtin.file;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.validation.ToolResult;
import org.remus.giteabot.agent.validation.Workspace;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Focused tests of {@link PatchFileTool}. */
class PatchFileToolTest {

    private final PatchFileTool tool = new PatchFileTool();

    @TempDir
    Path tempDir;

    private Logger toolLogger;
    private ListAppender<ILoggingEvent> logEvents;

    @BeforeEach
    void attachLogAppender() {
        toolLogger = (Logger) LoggerFactory.getLogger(PatchFileTool.class);
        logEvents = new ListAppender<>();
        logEvents.start();
        toolLogger.addAppender(logEvents);
    }

    @AfterEach
    void detachLogAppender() {
        toolLogger.detachAppender(logEvents);
    }

    @Test
    void replacesExactText() throws IOException {
        Path target = tempDir.resolve("Service.java");
        Files.writeString(target, "class Service {\n    private int x = 1;\n}\n");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("Service.java", "private int x = 1;", "private int x = 42;"));

        assertThat(result.success()).isTrue();
        assertThat(Files.readString(target)).contains("private int x = 42;");
    }

    @Test
    void searchTextNotFound_returnsFailure() throws IOException {
        Path target = tempDir.resolve("Service.java");
        Files.writeString(target, "class Service {}");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("Service.java", "does not exist", "replacement"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("search text not found");
    }

    @Test
    void successfulPatch_logsExactlyOneLineNamingPathAndTier() throws IOException {
        Files.writeString(tempDir.resolve("Service.java"), "class Service { int x = 1; }");

        tool.execute(Workspace.unmanaged(tempDir), List.of("Service.java", "int x = 1;", "int x = 2;"));

        assertThat(patchFileLogLines()).singleElement().satisfies(line ->
                assertThat(line).contains("Service.java").contains("EXACT"));
    }

    @Test
    void searchTextNotFound_logsPathAndStatus() throws IOException {
        Files.writeString(tempDir.resolve("Service.java"), "class Service {}");

        tool.execute(Workspace.unmanaged(tempDir), List.of("Service.java", "secret-looking search text", "replacement"));

        assertThat(patchFileLogLines()).singleElement().satisfies(line ->
                assertThat(line).contains("Service.java").contains("NOT_FOUND")
                        .doesNotContain("secret-looking search text"));
    }

    @Test
    void ambiguousSearchText_logsPathStatusAndMatchCount() throws IOException {
        Files.writeString(tempDir.resolve("Service.java"), "int x = 1;\nint y = 1;\nint z = 1;\n");

        tool.execute(Workspace.unmanaged(tempDir), List.of("Service.java", "= 1;", "= 2;"));

        assertThat(patchFileLogLines()).singleElement().satisfies(line ->
                assertThat(line).contains("Service.java").contains("AMBIGUOUS").contains("3"));
    }

    @Test
    void identicalReplacement_logsPathAndStatus() throws IOException {
        Files.writeString(tempDir.resolve("Service.java"), "class Service { int x = 1; }");

        tool.execute(Workspace.unmanaged(tempDir), List.of("Service.java", "int x = 1;", "int x = 1;"));

        assertThat(patchFileLogLines()).singleElement().satisfies(line ->
                assertThat(line).contains("Service.java").contains("NO_CHANGE"));
    }

    @Test
    void identicalReplacement_returnsFailure() throws IOException {
        Path target = tempDir.resolve("Service.java");
        Files.writeString(target, "class Service { int x = 1; }");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("Service.java", "int x = 1;", "int x = 1;"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("produced no changes");
    }

    @Test
    void crlfFile_lfSearch_appliesWithLineEndingTier() throws IOException {
        Path target = tempDir.resolve("Service.java");
        // File on disk uses CRLF (e.g. checked out on Windows or a .gitattributes rule).
        Files.writeString(target, "class Service {\r\n    private int x = 1;\r\n}\r\n");

        // LLM submits the search/replacement with LF (typical model output).
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("Service.java", "private int x = 1;\n", "private int x = 42;\n"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("normalized line endings");
        // CRLF is preserved on write.
        assertThat(Files.readString(target)).isEqualTo(
                "class Service {\r\n    private int x = 42;\r\n}\r\n");
    }

    /** INFO-and-above messages the service logged about {@code patch-file}. */
    private List<String> patchFileLogLines() {
        return logEvents.list.stream()
                .filter(e -> e.getLevel().isGreaterOrEqual(Level.INFO))
                .map(ILoggingEvent::getFormattedMessage)
                .filter(m -> m.startsWith("patch-file:"))
                .toList();
    }
}
