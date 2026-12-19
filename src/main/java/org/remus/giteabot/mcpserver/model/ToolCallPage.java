package org.remus.giteabot.mcpserver.model;

import java.util.List;

/** Result of {@code list_run_tool_calls}: one page of a run's tool calls. */
public record ToolCallPage(long runId, int page, int size, int totalPages, long totalCalls,
                           List<ToolCallDetails> calls) {
}
