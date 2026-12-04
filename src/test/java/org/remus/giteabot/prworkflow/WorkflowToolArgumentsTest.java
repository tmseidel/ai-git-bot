package org.remus.giteabot.prworkflow;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ToolArgumentsTest {

    @Test
    void requireString_returnsTheStringFormOfAPresentArgument() {
        assertThat(WorkflowToolArguments.requireString(Map.of("path", "README.md"), "path")).isEqualTo("README.md");
        assertThat(WorkflowToolArguments.requireString(Map.of("n", 3), "n")).isEqualTo("3");
    }

    @Test
    void requireString_rejectsMissingAndEmptyArguments() {
        Map<String, Object> args = new HashMap<>();
        args.put("empty", "");
        args.put("nothing", null);

        assertThatThrownBy(() -> WorkflowToolArguments.requireString(args, "path"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Missing required argument 'path'");
        assertThatThrownBy(() -> WorkflowToolArguments.requireString(args, "nothing"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Missing required argument 'nothing'");
        assertThatThrownBy(() -> WorkflowToolArguments.requireString(args, "empty"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Required argument 'empty' must not be empty");
    }
}
