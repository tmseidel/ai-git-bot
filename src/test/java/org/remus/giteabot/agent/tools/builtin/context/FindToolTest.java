package org.remus.giteabot.agent.tools.builtin.context;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Focused tests of {@link FindTool}. */
class FindToolTest {

    private final FindTool tool = new FindTool();

    @TempDir
    Path tempDir;

    @Test
    void matchesGlobPattern() throws IOException {
        Files.createDirectories(tempDir.resolve("src"));
        Files.writeString(tempDir.resolve("src/app.yml"), "name: app");
        Files.writeString(tempDir.resolve("src/Config.java"), "class Config {}");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("*.yml", "src"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("src/app.yml");
    }

    @Test
    void supportsShellStyleNameSyntax() throws IOException {
        Files.createDirectories(tempDir.resolve("src/main/java/org/example"));
        Files.writeString(tempDir.resolve("src/main/java/org/example/BotWebhookService.java"), "class BotWebhookService {}");
        Files.writeString(tempDir.resolve("src/main/java/org/example/BotWebhookService.txt"), "text");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("src/main/java", "-name", "BotWebhookService.java"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).isEqualTo("src/main/java/org/example/BotWebhookService.java");
    }

    @Test
    void supportsIncludeGlobAlongsideNameSyntax() throws IOException {
        Files.createDirectories(tempDir.resolve("src/main/java/org/example"));
        Files.writeString(tempDir.resolve("src/main/java/org/example/BotWebhookService.java"), "class BotWebhookService {}");
        Files.writeString(tempDir.resolve("src/main/java/org/example/BotWebhookService.kt"), "class BotWebhookService");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("src/main/java/org/example", "--include=*.java", "-name", "BotWebhookService.*"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).isEqualTo("src/main/java/org/example/BotWebhookService.java");
    }

    @Test
    void includeWithOnlyExclusionsKeepsEverythingElse() throws IOException {
        Files.createDirectories(tempDir.resolve("src"));
        Files.writeString(tempDir.resolve("src/App.java"), "class App {}");
        Files.writeString(tempDir.resolve("src/AppTest.java"), "class AppTest {}");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("src", "--include=!*Test.java", "-name", "*.java"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).isEqualTo("src/App.java");
    }

    @Test
    void invalidGlobFailsWithTheReason() throws IOException {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("*.{java,kt"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("*.{java,kt").contains("never closed");
    }

    @Test
    void skipsLeafSymlinks() throws IOException {
        Path workspace = tempDir.resolve("workspace");
        Path outside = tempDir.resolve("outside");
        Files.createDirectories(workspace);
        Files.createDirectories(outside);
        Files.writeString(outside.resolve("secret.txt"), "host-only-secret");
        Files.createSymbolicLink(workspace.resolve("linked-secret.txt"), outside.resolve("secret.txt"));

        ToolResult result = tool.execute(Workspace.unmanaged(workspace), List.of("*", "."));

        assertThat(result.output()).doesNotContain("linked-secret.txt");
    }
}
