package org.remus.giteabot.agent.tools.builtin.validation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.packagemanager.PackageManagerDetector;
import org.remus.giteabot.agent.packagemanager.YarnCommandBuilder;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.remus.giteabot.config.AgentConfigProperties;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** {@link YarnTool}: the checks it makes before it runs Yarn. */
class YarnToolTest {

    private final AgentConfigProperties config = new AgentConfigProperties();
    private final YarnTool tool = new YarnTool(new PackageManagerDetector(), new YarnCommandBuilder(config), new ToolCommandRunner(config));

    @TempDir
    Path workspace;

    @Test
    void yarnIsRefusedInAnNpmRepository() throws IOException {
        Files.writeString(workspace.resolve("package-lock.json"), "{}\n");

        ToolResult result = tool.execute(Workspace.unmanaged(workspace), List.of("install"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("managed by npm", "package-lock.json", "`npm` tool");
    }

    @Test
    void yarnWithoutArgumentsExplainsWhatItTakes() throws Exception {
        ToolResult result = tool.execute(Workspace.unmanaged(workspace), List.of());

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("install", "add", "remove");
    }
}
