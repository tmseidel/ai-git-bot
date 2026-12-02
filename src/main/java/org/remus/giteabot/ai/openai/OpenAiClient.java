package org.remus.giteabot.ai.openai;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.shared.AgentJackson;
import org.remus.giteabot.ai.AbstractAiClient;
import org.remus.giteabot.ai.ToolNameSanitizer;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.ToolCall;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * AI client implementation for OpenAI-compatible APIs.
 * Uses the Chat Completions endpoint with system prompt as a role message.
 *
 * <p>Step 6: implements native function calling via {@code tools[]} +
 * {@code tool_calls}. Activation is gated by the per-integration
 * {@code use_legacy_tool_calling} switch (see {@link org.remus.giteabot.admin.entity.AiIntegration}).</p>
 */
@Slf4j
public class OpenAiClient extends AbstractAiClient {

    private final RestClient restClient;
    private final boolean nativeToolsEnabled;
    private final OpenAiFlavor flavor;
    /**
     * Free-form switches sent as {@code chat_template_kwargs}; {@code null}
     * when {@code openai.chat-template-kwargs} is unset, so the server's own
     * defaults apply. The keys and value types are whatever the served
     * model's chat template expects — the bot never interprets them.
     */
    private final Map<String, Object> chatTemplateKwargs;
    private final ObjectMapper jackson = AgentJackson.mapper();

    public OpenAiClient(RestClient restClient, String model, int maxTokens,
                        boolean nativeToolsEnabled, OpenAiFlavor flavor,
                        Map<String, Object> chatTemplateKwargs) {
        super(model, maxTokens);
        this.restClient = restClient;
        this.nativeToolsEnabled = nativeToolsEnabled;
        this.flavor = flavor == null ? OpenAiFlavor.STANDARD : flavor;
        this.chatTemplateKwargs = chatTemplateKwargs;
    }

    @Override
    public boolean supportsNativeTools() {
        return nativeToolsEnabled;
    }

    @Override
    protected String sendReviewRequest(String systemPrompt, String effectiveModel,
                                       int maxTokens, String userMessage) {
        List<OpenAiRequest.Message> messages = new ArrayList<>();
        messages.add(OpenAiRequest.Message.builder().role("system").content(systemPrompt).build());
        messages.add(OpenAiRequest.Message.builder().role("user").content(userMessage).build());

        return doRequest(effectiveModel, maxTokens, messages, null, "review");
    }

    @Override
    protected String sendChatRequest(String systemPrompt, String effectiveModel,
                                     int maxTokens, List<AiMessage> conversationMessages) {
        List<OpenAiRequest.Message> messages = buildMessages(systemPrompt, conversationMessages);
        return doRequest(effectiveModel, maxTokens, messages, null, "chat");
    }

    @Override
    public ChatTurn chatWithTools(List<AiMessage> conversationHistory,
                                  String newUserMessage,
                                  List<ToolDescriptor> tools,
                                  String systemPrompt,
                                  String modelOverride,
                                  Integer maxTokensOverride) {
        boolean useNativeTools = supportsNativeTools() && tools != null && !tools.isEmpty();
        String effectivePrompt = useNativeTools ? systemPrompt : resolvePrompt(systemPrompt);
        String effectiveModel = (modelOverride != null && !modelOverride.isBlank())
                ? modelOverride : getModel();
        int effectiveMaxTokens = (maxTokensOverride != null && maxTokensOverride > 0)
                ? maxTokensOverride : getMaxTokens();

        List<AiMessage> fullHistory = new ArrayList<>(conversationHistory);
        if (!useNativeTools || (newUserMessage != null && !newUserMessage.isBlank())) {
            fullHistory.add(AiMessage.builder().role("user")
                    .content(newUserMessage == null ? "" : newUserMessage).build());
        }

        List<OpenAiRequest.Message> messages = buildMessages(effectivePrompt, fullHistory);
        List<OpenAiRequest.Tool> toolPayloads = useNativeTools ? tools.stream()
                .map(this::toToolPayload)
                .toList() : List.of();

        OpenAiRequest request = OpenAiRequest.builder()
                .model(effectiveModel)
                .maxTokens(effectiveMaxTokens)
                .reasoningEffort(flavor.reasoningEffort())
                .chatTemplateKwargs(chatTemplateKwargs)
                .messages(messages)
                .tools(useNativeTools ? toolPayloads : null)
                .build();

        log.info("OpenAI chat turn request: model={}, flavor={}, chat_template_kwargs={}, tools={}, history={}",
                effectiveModel, flavor.getId(), chatTemplateKwargs,
                toolPayloads.size(), messages.size());

        OpenAiResponse response = executeRequest(request);
        return interpret(request, response);
    }

    @Override
    public boolean isPromptTooLongError(HttpClientErrorException e) {
        String body = e.getResponseBodyAsString();
        if (body == null) {
            return false;
        }
        String normalized = body.toLowerCase(Locale.ROOT);
        return normalized.contains("maximum context length")
                || normalized.contains("too many tokens")
                || normalized.contains("max_completion_tokens");
    }

    private List<OpenAiRequest.Message> buildMessages(String systemPrompt,
                                                      List<AiMessage> conversationMessages) {
        List<OpenAiRequest.Message> messages = new ArrayList<>();
        messages.add(OpenAiRequest.Message.builder().role("system").content(systemPrompt).build());

        for (AiMessage m : conversationMessages) {
            if ("tool".equals(m.getRole())) {
                messages.add(OpenAiRequest.Message.builder()
                        .role("tool")
                        .toolCallId(m.getToolCallId())
                        .content(m.getToolResult() != null ? m.getToolResult() : m.getContent())
                        .build());
                continue;
            }
            OpenAiRequest.Message.MessageBuilder builder = OpenAiRequest.Message.builder()
                    .role(m.getRole())
                    .content(m.getContent());
            if (m.getToolCalls() != null && !m.getToolCalls().isEmpty()) {
                builder.toolCalls(m.getToolCalls().stream()
                        .map(this::toToolCallPayload)
                        .toList());
            }
            messages.add(builder.build());
        }
        return messages;
    }

    private OpenAiRequest.Tool toToolPayload(ToolDescriptor descriptor) {
        return OpenAiRequest.Tool.builder()
                .type("function")
                .function(OpenAiRequest.Function.builder()
                        .name(ToolNameSanitizer.sanitize(descriptor.name()))
                        .description(descriptor.description())
                        .parameters(descriptor.jsonSchema())
                        .build())
                .build();
    }

    private OpenAiRequest.ToolCallPayload toToolCallPayload(ToolCall call) {
        String args;
        try {
            args = call.args() == null ? "{}" : jackson.writeValueAsString(call.args());
        } catch (Exception e) {
            args = "{}";
        }
        return OpenAiRequest.ToolCallPayload.builder()
                .id(call.id())
                .type("function")
                .function(OpenAiRequest.FunctionCall.builder()
                        .name(ToolNameSanitizer.sanitize(call.name()))
                        .arguments(args)
                        .build())
                .build();
    }

    private ChatTurn interpret(OpenAiRequest request, OpenAiResponse response) {
        if (response == null) {
            log.warn("Empty response from OpenAI tool-call request");
            return new ChatTurn("", List.of(), StopReason.OTHER, 0L, 0L);
        }
        OpenAiResponse.Choice choice = response.getChoices() == null || response.getChoices().isEmpty()
                ? null : response.getChoices().getFirst();
        OpenAiResponse.Message message = choice == null ? null : choice.getMessage();
        String text = message != null && message.getContent() != null ? message.getContent() : "";
        StopReason reason = mapStopReason(choice == null ? null : choice.getFinishReason());

        List<ToolCall> calls = new ArrayList<>();
        if (message != null && message.getToolCalls() != null) {
            for (OpenAiResponse.ToolCallResponse tcr : message.getToolCalls()) {
                if (tcr.getFunction() == null || tcr.getFunction().getName() == null) {
                    continue;
                }
                JsonNode args;
                try {
                    String raw = tcr.getFunction().getArguments();
                    args = (raw == null || raw.isBlank())
                            ? jackson.createObjectNode()
                            : jackson.readTree(raw);
                } catch (Exception e) {
                    log.warn("Failed to parse tool-call arguments for {}: {}",
                            tcr.getFunction().getName(), e.getMessage());
                    args = jackson.createObjectNode();
                }
                calls.add(new ToolCall(tcr.getId(),
                        ToolNameSanitizer.desanitize(tcr.getFunction().getName()), args));
            }
            if (!calls.isEmpty() && reason == StopReason.END_TURN) {
                reason = StopReason.TOOL_USE;
            }
        }
        Integer inputTokens = null;
        Integer outputTokens = null;
        if (response.getUsage() != null) {
            inputTokens = response.getUsage().getPromptTokens();
            outputTokens = response.getUsage().getCompletionTokens();
            log.info("OpenAI chat-with-tools: {} prompt tokens, {} completion tokens, {} tool_call(s)",
                    inputTokens, outputTokens, calls.size());
            OpenAiResponse.PromptTokensDetails details = response.getUsage().getPromptTokensDetails();
            reportUsage(validUsageCount(inputTokens), validUsageCount(outputTokens),
                    details != null ? details.getCacheWriteTokens() : null,
                    details != null ? details.getCachedTokens() : null, request, response);
        }
        return ChatTurn.withReportedUsage(text, calls, reason,
                inputTokens == null ? null : inputTokens.longValue(),
                outputTokens == null ? null : outputTokens.longValue());
    }

    private StopReason mapStopReason(String finishReason) {
        if (finishReason == null) {
            return StopReason.OTHER;
        }
        return switch (finishReason) {
            case "stop" -> StopReason.END_TURN;
            case "tool_calls", "function_call" -> StopReason.TOOL_USE;
            case "length" -> StopReason.MAX_TOKENS;
            default -> StopReason.OTHER;
        };
    }

    private static Integer validUsageCount(Integer count) {
        // The legacy audit stores unavailable counters as zero; ChatTurn retains separate presence flags.
        return count == null || count < 0 ? null : count;
    }

    private String doRequest(String model, int maxTokens,
                             List<OpenAiRequest.Message> messages,
                             List<OpenAiRequest.Tool> tools, String context) {
        OpenAiRequest request = OpenAiRequest.builder()
                .model(model)
                .maxTokens(maxTokens)
                .reasoningEffort(flavor.reasoningEffort())
                .chatTemplateKwargs(chatTemplateKwargs)
                .messages(messages)
                .tools(tools)
                .build();

        OpenAiResponse response = executeRequest(request);

        return extractText(request, response, context);
    }

    private OpenAiResponse executeRequest(OpenAiRequest request) {
        return restClient.post()
                .uri("/v1/chat/completions")
                .body(request)
                .retrieve()
                .body(OpenAiResponse.class);
    }

    String extractText(OpenAiRequest request, OpenAiResponse response, String context) {
        if (response == null || response.getChoices() == null || response.getChoices().isEmpty()) {
            log.warn("Empty response from OpenAI API");
            return "Unable to generate " + context + " - empty response from AI.";
        }

        OpenAiResponse.Choice firstChoice = response.getChoices().getFirst();
        String content = firstChoice != null && firstChoice.getMessage() != null
                ? firstChoice.getMessage().getContent()
                : null;
        String finishReason = firstChoice != null ? firstChoice.getFinishReason() : null;
        if ("error".equals(finishReason)) {
            OpenAiResponse.Error error = firstChoice.getError() != null
                    ? firstChoice.getError()
                    : response.getError();
            String errorMessage = error != null && error.getMessage() != null
                    ? error.getMessage()
                    : "unknown provider error";
            log.warn("OpenAI API returned finish_reason=error: {}", errorMessage);
            return "Unable to generate %s - provider returned an error (%s).".formatted(context, errorMessage);
        }
        if (content == null || content.isBlank()) {
            log.warn("Empty response from OpenAI API (finish_reason={})", finishReason);
            if ("length".equals(finishReason)) {
                return """
                        Unable to generate %s - the model used its entire token budget without producing visible output \
                        (finish_reason=length; typical for reasoning models). \
                        Increase the max tokens setting of this AI integration.""".formatted(context);
            }
            return "Unable to generate " + context + " - empty response from AI.";
        }

        if (response.getUsage() != null) {
            log.info("OpenAI {} response: {} prompt tokens, {} completion tokens",
                    context,
                    response.getUsage().getPromptTokens(),
                    response.getUsage().getCompletionTokens());
            OpenAiResponse.PromptTokensDetails details = response.getUsage().getPromptTokensDetails();
            reportUsage(validUsageCount(response.getUsage().getPromptTokens()),
                    validUsageCount(response.getUsage().getCompletionTokens()),
                    details != null ? details.getCacheWriteTokens() : null,
                    details != null ? details.getCachedTokens() : null, request, response);
        }

        return content;
    }
}
