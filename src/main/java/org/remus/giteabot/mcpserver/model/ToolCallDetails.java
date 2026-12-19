package org.remus.giteabot.mcpserver.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.remus.giteabot.aiusage.entity.AiToolCall;

/** A tool call with a window of its arguments JSON. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ToolCallDetails(Long id,
                              Long interactionId,
                              int sequence,
                              String tool,
                              String source,
                              boolean ok,
                              long ms,
                              String error,
                              TextWindow arguments) {

    /** {@code call} with {@code argumentsLimit} characters of its arguments from {@code argumentsOffset}. */
    public static ToolCallDetails of(AiToolCall call, int argumentsOffset, int argumentsLimit) {
        String arguments = call.getArguments();
        TextWindow window = argumentsLimit == 0 && arguments != null
                ? TextWindow.lengthOnly(arguments.length())
                : TextWindow.of(arguments, argumentsOffset, argumentsLimit);
        return new ToolCallDetails(call.getId(), call.getInteraction().getId(), call.getSequence(), call.getToolName(),
                call.getSource(), call.isSuccess(), call.getDurationMs(), call.getErrorMessage(), window);
    }
}
