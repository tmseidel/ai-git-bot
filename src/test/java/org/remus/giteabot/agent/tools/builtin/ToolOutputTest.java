package org.remus.giteabot.agent.tools.builtin;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.agent.validation.model.ToolResult;

import static org.assertj.core.api.Assertions.assertThat;

class ToolOutputTest {

    private static final int CAP = ToolOutput.MAX_TOOL_OUTPUT_CHARS;

    @Test
    void outputUpToTheCapIsKeptWhole() {
        ToolResult result = ToolOutput.result(true, 0, "x".repeat(CAP), false);

        assertThat(result.output()).hasSize(CAP);
        assertThat(result.outputTruncated()).isFalse();
        assertThat(result.success()).isTrue();
        assertThat(result.exitCode()).isZero();
        assertThat(result.error()).isEmpty();
    }

    @Test
    void outputOverTheCapIsCutAndMarked() {
        ToolResult result = ToolOutput.result(false, 3, "x".repeat(CAP + 1), false);

        assertThat(result.output()).startsWith("x".repeat(CAP)).endsWith("\n... (output truncated)")
                .hasSize(CAP + "\n... (output truncated)".length());
        assertThat(result.outputTruncated()).isTrue();
        assertThat(result.success()).isFalse();
        assertThat(result.exitCode()).isEqualTo(3);
    }

    @Test
    void truncationByTheProducerIsKeptEvenForShortOutput() {
        ToolResult result = ToolOutput.result(true, 0, "short", true);

        assertThat(result.output()).isEqualTo("short");
        assertThat(result.outputTruncated()).isTrue();
    }

    @Test
    void nullOutputBecomesEmpty() {
        ToolResult result = ToolOutput.result(true, 0, null, false);

        assertThat(result.output()).isEmpty();
        assertThat(result.outputTruncated()).isFalse();
    }
}
