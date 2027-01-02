package org.remus.giteabot.workflowrun.model;

import java.util.List;

/**
 * One stored AI request or response, read for the Pretty view of the interaction details (#788).
 * Only a payload in state {@link State#OK} carries content; the response's single message is the
 * model's output.
 *
 * @param state        whether the payload could be read
 * @param model        the model named in the payload, or {@code null}
 * @param maxTokens    the request's output token limit, or {@code null}
 * @param stopReason   the response's stop reason as the provider wrote it, or {@code null}
 * @param systemPrompt the request's system prompt, or {@code null} when it has none
 * @param tools        the tools offered with the request
 * @param messages     the request's conversation in order, or the response's output message
 */
public record PrettyPayload(State state, String model, Integer maxTokens, String stopReason,
                            String systemPrompt, List<Tool> tools, List<PrettyMessage> messages) {

    public PrettyPayload {
        tools = List.copyOf(tools);
        messages = List.copyOf(messages);
    }

    /** Whether a payload could be read. */
    public enum State {
        /** Nothing was stored. */
        ABSENT,
        /** The stored text was cut at the raw payload length limit and is no longer valid JSON. */
        TRUNCATED,
        /** The stored text is not JSON, or not in a shape the Pretty view knows. */
        UNRECOGNISED,
        /** Read. */
        OK
    }

    /** A tool offered with a request; {@code description} may be {@code null}. */
    public record Tool(String name, String description) {
    }

    /** A payload without content in the given (not {@link State#OK}) state. */
    public static PrettyPayload of(State state) {
        return new PrettyPayload(state, null, null, null, null, List.of(), List.of());
    }

    public boolean ok() {
        return state == State.OK;
    }

    /** Every message but the last: the conversation the latest input continues. */
    public List<PrettyMessage> history() {
        return messages.isEmpty() ? List.of() : messages.subList(0, messages.size() - 1);
    }

    /** The last message: a request's latest input, a response's output; {@code null} when there is none. */
    public PrettyMessage latest() {
        return messages.isEmpty() ? null : messages.getLast();
    }

    public int systemPromptLength() {
        return systemPrompt == null ? 0 : systemPrompt.length();
    }
}
