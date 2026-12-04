package org.remus.giteabot.issueworkflow.triage;

import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.ToolCall;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

/** Native tool-call turns as the triage agent receives them from the model. */
final class TriageToolTurns {

    private static final ObjectMapper JSON = new ObjectMapper();

    private TriageToolTurns() {
    }

    /** A finished turn holding exactly one call of {@code toolName}. */
    static ChatTurn toolTurn(String toolName, String argsJson) {
        return new ChatTurn("", List.of(toolCall(toolName, argsJson)), StopReason.END_TURN, 0, 0);
    }

    /** A call of {@code toolName} with the given JSON arguments; the id names the tool. */
    static ToolCall toolCall(String toolName, String argsJson) {
        return new ToolCall("call-" + toolName, toolName, JSON.readTree(argsJson), Map.of());
    }
}
