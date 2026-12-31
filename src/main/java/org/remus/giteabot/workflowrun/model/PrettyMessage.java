package org.remus.giteabot.workflowrun.model;

import java.util.List;

/**
 * One message of a {@link PrettyPayload}, in a provider-neutral form: who wrote it and its parts
 * (text, tool calls, tool results) in their original order.
 */
public record PrettyMessage(Role role, List<Part> parts) {

    public PrettyMessage {
        parts = List.copyOf(parts);
    }

    /** Who a message comes from. A message carrying only tool results is a {@link #TOOL} message. */
    public enum Role { USER, ASSISTANT, TOOL }

    /** What a part holds. */
    public enum Kind { TEXT, TOOL_CALL, TOOL_RESULT }

    /**
     * One part of a message. {@code name} is the tool's name for tool calls and tool results (or
     * the call's id when the name is unknown), {@code null} for text; {@code text} is the text, the
     * call's arguments or the result, JSON indented.
     */
    public record Part(Kind kind, String name, String text) {
    }

    /** The number of tool calls in this message. */
    public long toolCallCount() {
        return parts.stream().filter(part -> part.kind() == Kind.TOOL_CALL).count();
    }
}
