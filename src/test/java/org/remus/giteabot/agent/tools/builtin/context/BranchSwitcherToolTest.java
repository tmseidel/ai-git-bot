package org.remus.giteabot.agent.tools.builtin.context;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.remus.giteabot.config.AgentConfigProperties;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Focused tests of {@link BranchSwitcherTool}. */
class BranchSwitcherToolTest {

    private final BranchSwitcherTool tool = new BranchSwitcherTool(new ToolCommandRunner(new AgentConfigProperties()));

    @TempDir
    Path tempDir;

    @Test
    void invalidBranchName_returnsFailure() throws Exception {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("../main"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("Invalid branch name");
    }

    @Test
    void missingArgs_returnsFailure() throws Exception {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of());

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("requires a branch name argument");
    }

    @Test
    void blankBranch_returnsFailure() throws Exception {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), List.of("   "));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("requires a non-empty branch name");
    }
}
