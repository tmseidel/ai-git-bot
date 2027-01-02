package org.remus.giteabot.agent.tools.builtin.validation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.remus.giteabot.agent.tools.builtin.ToolCommandRunner;
import org.remus.giteabot.agent.validation.Workspace;
import org.remus.giteabot.agent.tools.model.ToolResult;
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

    /** #784: the exit code of inline code says nothing about the project. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "python3 | -c;import os", "python3 | -Bc;pass", "python3 | -cpass", "python3 | -W;ignore;-I;-c;pass",
            "ruby | -e;puts 1", "ruby | -ne;puts 1", "ruby | -r;json;-e;puts 1"})
    void inlineCodeIsRefused(String binary, String arguments) {
        ToolResult result = tool.execute(Workspace.unmanaged(tempDir), binary, List.of(arguments.split(";")));

        assertThat(result.success()).isFalse();
        assertThat(result.exitCode()).isEqualTo(-1);
        assertThat(result.error()).contains("`" + binary + "`", "does not run inline code", "`execute-code`");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "python3 | -m;pytest;-c;pytest.ini", "python3 | -m;py_compile;a.py", "python3 | a.py;-c;x",
            "python3 | --version", "ruby | -c;a.rb", "ruby | -W:no-deprecated;a.rb", "ruby | a.rb;-e;x",
            "ruby | -I;test;a.rb", "make | -e;test", "gcc | -c;a.c"})
    void filesModulesAndOtherToolsAreNotInlineCode(String binary, String arguments) {
        assertThat(InlineCodeCheck.runsInlineCode(binary, List.of(arguments.split(";")))).isFalse();
    }
}
