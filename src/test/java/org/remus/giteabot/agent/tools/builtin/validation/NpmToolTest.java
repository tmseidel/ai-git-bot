package org.remus.giteabot.agent.tools.builtin.validation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.packagemanager.PackageManagerDetector;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.tools.builtin.validation.PathBinaryTool;
import org.remus.giteabot.agent.validation.ToolResult;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.config.AgentConfigProperties;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** {@link NpmTool}: npm is refused in a Yarn checkout, even when the bot offers it. */
class NpmToolTest {

    private final NpmTool tool = new NpmTool(new PackageManagerDetector(), new PathBinaryTool(new ToolCommandRunner(new AgentConfigProperties())));

    @TempDir
    Path workspace;

    @Test
    void npmIsRefusedInARepositoryWithAYarnLockfile() throws IOException {
        Files.writeString(workspace.resolve("yarn.lock"), "# yarn lockfile v1\n");

        ToolResult result = tool.execute(Workspace.unmanaged(workspace), List.of("install"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("managed by Yarn", "yarn.lock", "`yarn` tool");
    }

    @Test
    void npmIsNotRefusedForAnNpmRepository() throws IOException {
        Files.writeString(workspace.resolve("package.json"), "{\"name\": \"app\"}\n");
        Files.writeString(workspace.resolve("package-lock.json"), "{}\n");

        ToolResult result = tool.execute(Workspace.unmanaged(workspace), List.of("--version"));

        // The command itself may or may not exist in the test image; either way the refusal
        // must not fire, because this repository is not Yarn-managed.
        assertThat(result.error()).doesNotContain("managed by Yarn");
    }

}
