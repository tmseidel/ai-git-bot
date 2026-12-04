package org.remus.giteabot.agent.codeexecution;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PythonExecutionOutcomeTest {

    @Test
    void compatibilityConstructorDoesNotClaimTruncation() {
        assertThat(new PythonExecutionOutcome(true, 0, "complete output", "").outputTruncated()).isFalse();
    }
}
