package org.remus.giteabot.mcpserver.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.remus.giteabot.aiusage.model.ToolCallRow;

/** A tool call the model requested, without its arguments. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ToolCallSummary(Long id, String tool, String source, boolean ok, long ms, String error) {

    public static ToolCallSummary of(ToolCallRow call) {
        return new ToolCallSummary(call.id(), call.toolName(), call.source(), call.success(), call.durationMs(),
                RunSummary.summary(call.errorMessage()));
    }
}
