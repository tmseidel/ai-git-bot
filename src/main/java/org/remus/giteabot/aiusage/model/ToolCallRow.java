package org.remus.giteabot.aiusage.model;

import org.remus.giteabot.aiusage.entity.AiToolCall;

/** An {@link AiToolCall} without its arguments, which can be large. */
public record ToolCallRow(
        Long id,
        Long interactionId,
        int sequence,
        String source,
        String toolName,
        boolean success,
        long durationMs,
        String errorMessage) {
}
