package org.remus.giteabot.agent.validation.model;

/**
 * Result of a tool execution containing exit code, stdout, and any error message.
 */
public record ToolResult(
        boolean success,
        int exitCode,
        String output,
        String error,
        boolean outputTruncated
) {
    /** Warning shared by native, legacy and nested tool-result rendering. */
    public static final String TRUNCATED_OUTPUT_WARNING = "Output is truncated; this is not complete evidence.";

    /** Compatibility constructor for results without known output truncation. */
    public ToolResult(boolean success, int exitCode, String output, String error) {
        this(success, exitCode, output, error, false);
    }

    public static ToolResult failure(String error) {
        return new ToolResult(false, -1, "", error);
    }

    /** Why the call failed, for the audit log: the error, else the exit code; {@code null} on success. */
    public String failureMessage() {
        if (success) {
            return null;
        }
        return error != null && !error.isBlank() ? error : "Exit code " + exitCode;
    }
    /**
     * Formats the result for sending to the AI.
     */
    public String formatForAi() {
        StringBuilder sb = new StringBuilder();
        sb.append("Exit code: ").append(exitCode).append("\n");
        if (outputTruncated) sb.append(TRUNCATED_OUTPUT_WARNING).append('\n');
        if (!error.isEmpty()) {
            sb.append("Error: ").append(error).append("\n");
        }
        if (!output.isEmpty()) {
            sb.append("Output:\n```\n").append(output).append("```\n");
        }
        return sb.toString();
    }
}
