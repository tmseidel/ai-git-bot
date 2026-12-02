package org.remus.giteabot.agent.tools.builtin.validation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.remus.giteabot.config.AgentConfigProperties;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Focused tests of {@link PathBinaryTool}: the named binary runs from {@code PATH} in the workspace. */
@DisabledOnOs(OS.WINDOWS)
class PathBinaryToolTest {

    private final PathBinaryTool tool = new PathBinaryTool(new ToolCommandRunner(new AgentConfigProperties()));

    @TempDir
    Path tempDir;

    @Test
    void runsTheBinaryInTheWorkspaceWithTheArguments() throws Exception {
        Files.writeString(tempDir.resolve("marker.txt"), "x");

        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), "ls", List.of("-1"));

        assertThat(result.success()).isTrue();
        assertThat(result.output()).contains("marker.txt");
    }

    @Test
    void nullArgumentsRunTheBinaryWithoutArguments() throws Exception {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), "true", null);

        assertThat(result.success()).isTrue();
    }

}
