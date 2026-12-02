package org.remus.giteabot.agent.tools.builtin;

import org.remus.giteabot.agent.validation.model.ToolResult;
import org.remus.giteabot.util.TextSupport;

/** The output cap every built-in tool applies before its result goes back to the model. */
public final class ToolOutput {

    public static final int MAX_TOOL_OUTPUT_CHARS = 10_000;

    private ToolOutput() {
    }

    /**
     * A result whose output is cut to {@value #MAX_TOOL_OUTPUT_CHARS} characters. It is marked as
     * truncated when it was cut here or {@code alreadyTruncated} says the producer cut it before.
     */
    public static ToolResult result(boolean success, int exitCode, String output, boolean alreadyTruncated) {
        boolean truncated = alreadyTruncated || output != null && output.length() > MAX_TOOL_OUTPUT_CHARS;
        String capped = TextSupport.truncate(TextSupport.nullToEmpty(output), MAX_TOOL_OUTPUT_CHARS,
                "\n... (output truncated)");
        return new ToolResult(success, exitCode, capped, "", truncated);
    }
}
