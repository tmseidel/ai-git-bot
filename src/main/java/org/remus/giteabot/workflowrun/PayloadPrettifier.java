package org.remus.giteabot.workflowrun;

import org.remus.giteabot.agent.shared.AgentJackson;
import org.remus.giteabot.aiusage.model.AiUsageRawPayload;
import org.remus.giteabot.workflowrun.model.PrettyMessage;
import org.remus.giteabot.workflowrun.model.PrettyMessage.Kind;
import org.remus.giteabot.workflowrun.model.PrettyMessage.Part;
import org.remus.giteabot.workflowrun.model.PrettyMessage.Role;
import org.remus.giteabot.workflowrun.model.PrettyPayload;
import org.remus.giteabot.workflowrun.model.PrettyPayload.State;
import org.remus.giteabot.workflowrun.model.PrettyPayloads;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads stored raw payloads (the providers' own request and response bodies, see
 * {@code AbstractAiClient.reportUsage}) into the provider-neutral {@link PrettyPayload} of the
 * Pretty view (#788). The format is recognised from the JSON's shape, as an interaction does not
 * record its provider:
 * <ul>
 *   <li>{@code messages[]}: Anthropic (content blocks, top-level {@code system}) and the
 *       OpenAI-style APIs (OpenAI, OpenRouter, Ollama: {@code role: system|tool}, {@code tool_calls});</li>
 *   <li>{@code contents[]}: Google ({@code parts[]} with {@code functionCall} / {@code functionResponse});</li>
 *   <li>{@code prompt}: llama.cpp's completion request, a ChatML text.</li>
 * </ul>
 * Text that cannot be parsed is {@link State#TRUNCATED} when it reaches the length limit, else
 * {@link State#UNRECOGNISED}; the JSON view still shows it as stored.
 */
final class PayloadPrettifier {

    private static final Pattern CHATML = Pattern.compile(
            "<\\|im_start\\|>([\\w-]+)\\n(.*?)(?:<\\|im_end\\|>|\\z)", Pattern.DOTALL);

    private PayloadPrettifier() {
    }

    static PrettyPayloads prettify(AiUsageRawPayload raw, int maxRawPayloadLength) {
        return new PrettyPayloads(request(raw.rawRequest(), maxRawPayloadLength),
                response(raw.rawResponse(), maxRawPayloadLength), maxRawPayloadLength);
    }

    static PrettyPayload request(String json, int maxRawPayloadLength) {
        JsonNode root = parse(json);
        if (root == null) {
            return PrettyPayload.of(unreadable(json, maxRawPayloadLength));
        }
        PrettyPayload payload = null;
        if (root.path("contents").isArray()) {
            payload = googleRequest(root);
        } else if (root.path("messages").isArray()) {
            payload = chatRequest(root);
        } else if (root.path("prompt").isString()) {
            payload = chatMlRequest(root);
        }
        return payload != null ? payload : PrettyPayload.of(State.UNRECOGNISED);
    }

    static PrettyPayload response(String json, int maxRawPayloadLength) {
        JsonNode root = parse(json);
        if (root == null) {
            return PrettyPayload.of(unreadable(json, maxRawPayloadLength));
        }
        String model = text(root.path("model"));
        if (root.path("content").isArray()) {
            // Anthropic
            return output(model, text(root.path("stop_reason")), blocksMessage("assistant", root.path("content"), new HashMap<>()));
        }
        if (root.path("choices").isArray() && !root.path("choices").isEmpty()) {
            // OpenAI-style chat completion; llama.cpp's completion has text instead of a message
            JsonNode choice = root.path("choices").get(0);
            PrettyMessage message = choice.path("message").isObject()
                    ? chatMessage(choice.path("message"), new HashMap<>(), new StringBuilder())
                    : new PrettyMessage(Role.ASSISTANT, textParts(choice.path("text")));
            return output(model, text(choice.path("finish_reason")), message);
        }
        if (root.path("message").isObject()) {
            // Ollama
            return output(model, text(root.path("done_reason")),
                    chatMessage(root.path("message"), new HashMap<>(), new StringBuilder()));
        }
        if (root.path("candidates").isArray() && !root.path("candidates").isEmpty()) {
            // Google
            JsonNode candidate = root.path("candidates").get(0);
            return output(text(root.path("modelVersion")), text(candidate.path("finishReason")),
                    googleMessage(candidate.path("content")));
        }
        return PrettyPayload.of(State.UNRECOGNISED);
    }

    private static PrettyPayload output(String model, String stopReason, PrettyMessage message) {
        PrettyMessage assistant = message == null ? new PrettyMessage(Role.ASSISTANT, List.of())
                : new PrettyMessage(Role.ASSISTANT, message.parts());
        return new PrettyPayload(State.OK, model, null, stopReason, null, List.of(), List.of(assistant));
    }

    // ---- requests -------------------------------------------------------------------------

    private static PrettyPayload chatRequest(JsonNode root) {
        StringBuilder system = new StringBuilder();
        appendSystem(system, blocksText(root.path("system")));
        Map<String, String> toolNames = new HashMap<>();
        List<PrettyMessage> messages = new ArrayList<>();
        for (JsonNode message : root.path("messages")) {
            PrettyMessage pretty = chatMessage(message, toolNames, system);
            if (pretty != null) {
                messages.add(pretty);
            }
        }
        List<PrettyPayload.Tool> tools = new ArrayList<>();
        for (JsonNode tool : root.path("tools")) {
            JsonNode function = tool.path("function").isObject() ? tool.path("function") : tool;
            if (text(function.path("name")) != null) {
                tools.add(new PrettyPayload.Tool(text(function.path("name")), text(function.path("description"))));
            }
        }
        return new PrettyPayload(State.OK, text(root.path("model")),
                firstInt(root.path("max_tokens"), root.path("max_completion_tokens"), root.path("options").path("num_predict")),
                null, systemOrNull(system), tools, messages);
    }

    /**
     * One message of a {@code messages[]} API; system messages go into {@code system} and give
     * {@code null}. Tool call ids are remembered in {@code toolNames} so a later result can name its tool.
     */
    private static PrettyMessage chatMessage(JsonNode message, Map<String, String> toolNames, StringBuilder system) {
        String role = text(message.path("role"));
        if ("system".equals(role) || "developer".equals(role)) {
            appendSystem(system, blocksText(message.path("content")));
            return null;
        }
        if ("tool".equals(role)) {
            String id = text(message.path("tool_call_id"));
            String name = id != null && toolNames.containsKey(id) ? toolNames.get(id)
                    : firstNonNull(text(message.path("name")), id);
            return new PrettyMessage(Role.TOOL, List.of(new Part(Kind.TOOL_RESULT, name, resultText(message.path("content")))));
        }
        PrettyMessage pretty = blocksMessage(role, message.path("content"), toolNames);
        List<Part> parts = new ArrayList<>(pretty.parts());
        for (JsonNode call : message.path("tool_calls")) {
            JsonNode function = call.path("function");
            String name = text(function.path("name"));
            String id = text(call.path("id"));
            if (id != null && name != null) {
                toolNames.put(id, name);
            }
            parts.add(new Part(Kind.TOOL_CALL, name, json(function.path("arguments"))));
        }
        return new PrettyMessage(pretty.role(), parts);
    }

    /** A message whose content is a string or a list of (Anthropic or OpenAI) content blocks. */
    private static PrettyMessage blocksMessage(String role, JsonNode content, Map<String, String> toolNames) {
        List<Part> parts = new ArrayList<>();
        if (content.isArray()) {
            for (JsonNode block : content) {
                switch (block.path("type").asString()) {
                    case "text" -> parts.addAll(textParts(block.path("text")));
                    case "tool_use" -> {
                        String name = text(block.path("name"));
                        String id = text(block.path("id"));
                        if (id != null && name != null) {
                            toolNames.put(id, name);
                        }
                        parts.add(new Part(Kind.TOOL_CALL, name, json(block.path("input"))));
                    }
                    case "tool_result" -> {
                        String id = text(block.path("tool_use_id"));
                        parts.add(new Part(Kind.TOOL_RESULT, toolNames.getOrDefault(id, id), resultText(block.path("content"))));
                    }
                    default -> {
                        // images, thinking and other blocks: not shown in the Pretty view
                    }
                }
            }
        } else {
            parts.addAll(textParts(content));
        }
        return new PrettyMessage(roleOf(role, parts), parts);
    }

    private static PrettyPayload googleRequest(JsonNode root) {
        StringBuilder system = new StringBuilder();
        appendSystem(system, partsText(root.path("systemInstruction").path("parts")));
        List<PrettyMessage> messages = new ArrayList<>();
        for (JsonNode content : root.path("contents")) {
            messages.add(googleMessage(content));
        }
        List<PrettyPayload.Tool> tools = new ArrayList<>();
        for (JsonNode tool : root.path("tools")) {
            for (JsonNode declaration : tool.path("functionDeclarations")) {
                tools.add(new PrettyPayload.Tool(text(declaration.path("name")), text(declaration.path("description"))));
            }
        }
        return new PrettyPayload(State.OK, text(root.path("model")),
                firstInt(root.path("generationConfig").path("maxOutputTokens")), null, systemOrNull(system), tools, messages);
    }

    private static PrettyMessage googleMessage(JsonNode content) {
        List<Part> parts = new ArrayList<>();
        for (JsonNode part : content.path("parts")) {
            if (part.path("functionCall").isObject()) {
                parts.add(new Part(Kind.TOOL_CALL, text(part.path("functionCall").path("name")),
                        json(part.path("functionCall").path("args"))));
            } else if (part.path("functionResponse").isObject()) {
                parts.add(new Part(Kind.TOOL_RESULT, text(part.path("functionResponse").path("name")),
                        json(part.path("functionResponse").path("response"))));
            } else {
                parts.addAll(textParts(part.path("text")));
            }
        }
        String role = text(content.path("role"));
        return new PrettyMessage(roleOf("model".equals(role) ? "assistant" : role, parts), parts);
    }

    /** llama.cpp: one ChatML prompt; the trailing, empty assistant turn is the generation prompt. */
    private static PrettyPayload chatMlRequest(JsonNode root) {
        String prompt = root.path("prompt").asString();
        StringBuilder system = new StringBuilder();
        List<PrettyMessage> messages = new ArrayList<>();
        Matcher matcher = CHATML.matcher(prompt);
        while (matcher.find()) {
            String role = matcher.group(1);
            String text = matcher.group(2);
            if ("system".equals(role)) {
                appendSystem(system, text);
            } else if (!text.isBlank() || matcher.end() < prompt.length()) {
                List<Part> parts = text.isBlank() ? List.of() : List.of(new Part(Kind.TEXT, null, text.strip()));
                messages.add(new PrettyMessage(roleOf(role, parts), parts));
            }
        }
        if (messages.isEmpty() && system.isEmpty()) {
            messages.add(new PrettyMessage(Role.USER, textParts(root.path("prompt"))));
        }
        return new PrettyPayload(State.OK, text(root.path("model")), firstInt(root.path("max_tokens")),
                null, systemOrNull(system), List.of(), messages);
    }

    // ---- helpers ---------------------------------------------------------------------------

    private static Role roleOf(String role, List<Part> parts) {
        if ("assistant".equals(role)) {
            return Role.ASSISTANT;
        }
        if ("tool".equals(role)
                || (!parts.isEmpty() && parts.stream().allMatch(part -> part.kind() == Kind.TOOL_RESULT))) {
            return Role.TOOL;
        }
        return Role.USER;
    }

    private static JsonNode parse(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode root = AgentJackson.mapper().readTree(json);
            return root != null && root.isObject() ? root : null;
        } catch (JacksonException e) {
            return null;
        }
    }

    private static State unreadable(String json, int maxRawPayloadLength) {
        if (json == null || json.isBlank()) {
            return State.ABSENT;
        }
        return maxRawPayloadLength > 0 && json.length() >= maxRawPayloadLength ? State.TRUNCATED : State.UNRECOGNISED;
    }

    private static List<Part> textParts(JsonNode node) {
        String text = text(node);
        return text == null || text.isBlank() ? List.of() : List.of(new Part(Kind.TEXT, null, text));
    }

    /** A system prompt or message content as text: a string, or the text of its content blocks. */
    private static String blocksText(JsonNode node) {
        if (node.isString()) {
            return node.asString();
        }
        if (node.isArray()) {
            List<String> texts = new ArrayList<>();
            for (JsonNode block : node) {
                if (block.isString()) {
                    texts.add(block.asString());
                } else if (block.path("text").isString()) {
                    texts.add(block.path("text").asString());
                }
            }
            return String.join("\n\n", texts);
        }
        return null;
    }

    private static String partsText(JsonNode parts) {
        List<String> texts = new ArrayList<>();
        for (JsonNode part : parts) {
            if (part.path("text").isString()) {
                texts.add(part.path("text").asString());
            }
        }
        return String.join("\n\n", texts);
    }

    /** A tool result: a string, the text of its content blocks, or else its JSON. */
    private static String resultText(JsonNode node) {
        if (node.isArray()) {
            String text = blocksText(node);
            return text.isEmpty() ? json(node) : text;
        }
        return node.isString() ? node.asString() : json(node);
    }

    /** The value as indented JSON; a string holding JSON (OpenAI's arguments) is parsed first. */
    private static String json(JsonNode node) {
        if (node.isMissingNode() || node.isNull()) {
            return "";
        }
        JsonNode value = node;
        if (node.isString()) {
            JsonNode parsed = parseAny(node.asString());
            if (parsed == null || !(parsed.isObject() || parsed.isArray())) {
                return node.asString();
            }
            value = parsed;
        }
        try {
            return AgentJackson.mapper().writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (JacksonException e) {
            return value.toString();
        }
    }

    private static JsonNode parseAny(String text) {
        try {
            return AgentJackson.mapper().readTree(text);
        } catch (JacksonException e) {
            return null;
        }
    }

    private static void appendSystem(StringBuilder system, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (!system.isEmpty()) {
            system.append("\n\n");
        }
        system.append(text);
    }

    private static String systemOrNull(StringBuilder system) {
        return system.isEmpty() ? null : system.toString();
    }

    private static String text(JsonNode node) {
        return node.isString() ? node.asString() : null;
    }

    private static Integer firstInt(JsonNode... nodes) {
        for (JsonNode node : nodes) {
            if (node.isNumber() && node.canConvertToInt()) {
                return node.asInt();
            }
        }
        return null;
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }
}
