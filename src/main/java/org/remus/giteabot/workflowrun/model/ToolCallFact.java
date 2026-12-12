package org.remus.giteabot.workflowrun.model;

/**
 * One recorded tool call, reduced to what the tool usage tables aggregate ({@link ToolUsage}).
 *
 * @param runId         the workflow run the call belongs to
 * @param interactionId the AI interaction (round) that requested the call
 * @param source        MCP server name, or {@code built-in}
 * @param errorMessage  the error of a failed call; may be {@code null} even then
 */
public record ToolCallFact(long runId,
                           long interactionId,
                           String source,
                           String toolName,
                           long durationMs,
                           boolean success,
                           String errorMessage) {
}
