package org.remus.giteabot.agent.tools.builtin;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.remus.giteabot.agent.validation.model.ToolResult;
import org.remus.giteabot.config.AgentConfigProperties;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisabledOnOs(OS.WINDOWS)
class ToolCommandRunnerTest {

    private final AgentConfigProperties config = new AgentConfigProperties();
    private final ToolCommandRunner runner = new ToolCommandRunner(config);

    @TempDir
    Path tempDir;

    @Test
    void runsInTheWorkspaceAndReportsTheExitCode() throws Exception {
        Files.writeString(tempDir.resolve("marker.txt"), "x");

        ToolResult listed = runner.run(tempDir, "ls");
        ToolResult failed = runner.run(tempDir, "sh", "-c", "echo boom; exit 3");

        assertThat(listed.success()).isTrue();
        assertThat(listed.exitCode()).isZero();
        assertThat(listed.output()).contains("marker.txt");
        assertThat(failed.success()).isFalse();
        assertThat(failed.exitCode()).isEqualTo(3);
        assertThat(failed.output()).contains("boom");
    }

    @Test
    void stderrIsMergedIntoTheOutput() {
        ToolResult result = runner.run(tempDir, "sh", "-c", "echo to-stderr >&2");

        assertThat(result.output()).contains("to-stderr");
    }

    @Test
    void extraEnvironmentReachesTheCommand() {
        ToolResult result = runner.run(tempDir, new String[]{"sh", "-c", "echo $TOOL_RUNNER_TEST"},
                Map.of("TOOL_RUNNER_TEST", "set-by-the-tool"));

        assertThat(result.output()).contains("set-by-the-tool");
    }

    @Test
    void aCommandOverTheTimeoutIsStopped() {
        config.getValidation().setToolTimeoutSeconds(1);

        ToolResult result = runner.run(tempDir, "sleep", "10");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).isEqualTo("Tool execution timed out after 1 seconds");
    }

    @Test
    void anUnknownCommandIsAFailedResultNotAnException() {
        ToolResult result = runner.run(tempDir, "no-such-binary-xyz");

        // on Linux setsid reports it (exit code, message in the output), elsewhere the process start fails
        assertThat(result.success()).isFalse();
        assertThat(result.exitCode()).isNotZero();
        assertThat(result.output() + result.error()).contains("no-such-binary-xyz");
    }

    @Test
    void byteTruncationBelowTheCharacterCapIsStillReported() {
        Assumptions.assumeTrue(Files.isExecutable(Path.of("/usr/bin/python3")), "python3 is not installed");

        ToolResult result = runner.run(tempDir, "python3", "-c", "print('x' + chr(0x4e00) * 4000, end='')");

        assertThat(result.success()).isTrue();
        assertThat(result.output()).hasSizeLessThan(ToolOutput.MAX_TOOL_OUTPUT_CHARS).doesNotContain("output truncated");
        assertThat(result.outputTruncated()).isTrue();
        assertThat(result.formatForAi()).contains("not complete evidence");
    }
}
