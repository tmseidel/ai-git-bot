package org.remus.giteabot.agent.tools.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ToolResultTest {

    @Test
    void formatForAi_warnsWhenOutputWasTruncated() {
        ToolResult tool = new ToolResult(true, 0, "partial output", "", true);

        assertThat(tool.formatForAi()).contains("partial output").contains("not complete evidence");
    }

    @Test
    void formatForAi_doesNotWarnWhenOutputIsComplete() {
        ToolResult tool = new ToolResult(true, 0, "complete output", "", false);

        assertThat(tool.formatForAi()).contains("complete output").doesNotContain("not complete evidence");
    }

    @Test
    void compatibilityConstructorDoesNotClaimTruncation() {
        ToolResult tool = new ToolResult(true, 0, "complete output", "");

        assertThat(tool.outputTruncated()).isFalse();
        assertThat(tool.formatForAi()).contains("complete output").doesNotContain("not complete evidence");
    }
}
