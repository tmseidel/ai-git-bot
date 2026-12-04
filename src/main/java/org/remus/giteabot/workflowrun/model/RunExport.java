package org.remus.giteabot.workflowrun.model;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import org.remus.giteabot.aiusage.entity.AiToolCall;
import org.remus.giteabot.aiusage.model.InteractionRow;
import org.remus.giteabot.workflowrun.entity.WorkflowRun;

import java.util.List;

/**
 * One run in the JSON export: the run's columns, then its interactions (without raw payloads)
 * with their tool calls. Serialized as is, so a new column appears in the export by itself.
 */
public record RunExport(@JsonUnwrapped WorkflowRun run, List<Interaction> interactions) {

    public record Interaction(@JsonUnwrapped InteractionRow row, List<AiToolCall> toolCalls) {
    }
}
