package org.remus.giteabot.ai.openai;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.agent.shared.AgentJackson;
import org.remus.giteabot.ai.AbstractAiClient;
import org.remus.giteabot.ai.JsonReplyScope;
import org.remus.giteabot.ai.ProviderErrorResponse;
import org.remus.giteabot.ai.ToolNameSanitizer;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.ToolCall;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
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
    /**
     * Sends {@code response_format: json_object} on calls inside a {@link JsonReplyScope} that
     * advertise no tools — the integration's structured-output switch.
     */
    private final boolean structuredOutput;
    private final ObjectMapper jackson = AgentJackson.mapper();

    public OpenAiClient(RestClient restClient, String model, int maxTokens,
                        boolean nativeToolsEnabled, OpenAiFlavor flavor,
                        Map<String, Object> chatTemplateKwargs) {
        this(restClient, model, maxTokens, nativeToolsEnabled, flavor, chatTemplateKwargs, false);
    }

    public OpenAiClient(RestClient restClient, String model, int maxTokens,
                        boolean nativeToolsEnabled, OpenAiFlavor flavor,
                        Map<String, Object> chatTemplateKwargs, boolean structuredOutput) {
        super(model, maxTokens);
        this.restClient = restClient;
        this.nativeToolsEnabled = nativeToolsEnabled;
        this.flavor = flavor == null ? OpenAiFlavor.STANDARD : flavor;
        this.chatTemplateKwargs = chatTemplateKwargs;
        this.structuredOutput = structuredOutput;
    }

    @Override
    public boolean supportsNativeTools() {
        return nativeToolsEnabled;
    }

    @Override
    public ChatTurn chat(List<AiMessage> conversationHistory,
                         String newUserMessage,
                         List<ToolDescriptor> tools,
                         String systemPrompt,
                         Integer maxTokensOverride) {
        boolean useNativeTools = supportsNativeTools() && tools != null && !tools.isEmpty();
        String effectivePrompt = useNativeTools ? systemPrompt : resolvePrompt(systemPrompt);
        String effectiveModel = getModel();
        int effectiveMaxTokens = resolveMaxTokens(maxTokensOverride);

        List<AiMessage> fullHistory = new ArrayList<>(conversationHistory);
        if (!useNativeTools || (newUserMessage != null && !newUserMessage.isBlank())) {
            fullHistory.add(AiMessage.builder().role("user")
                    .content(newUserMessage == null ? "" : newUserMessage).build());
        }

        List<OpenAiRequest.Message> messages = buildMessages(effectivePrompt, fullHistory);
        List<OpenAiRequest.Tool> toolPayloads = useNativeTools ? tools.stream()
                .map(this::toToolPayload)
                .toList() : List.of();
        // Never next to tools: llama.cpp rejects constrained output together with tools[].
        boolean jsonReply = structuredOutput && !useNativeTools && JsonReplyScope.isActive();

        OpenAiRequest request = OpenAiRequest.builder()
                .model(effectiveModel)
                .maxTokens(effectiveMaxTokens)
                .reasoningEffort(flavor.reasoningEffort())
                .chatTemplateKwargs(chatTemplateKwargs)
                .messages(messages)
                .tools(useNativeTools ? toolPayloads : null)
                .responseFormat(jsonReply ? OpenAiRequest.ResponseFormat.JSON_OBJECT : null)
                .build();

        log.info("OpenAI chat turn request: model={}, flavor={}, chat_template_kwargs={}, tools={}, history={}, json_reply={}",
                effectiveModel, flavor.getId(), chatTemplateKwargs,
                toolPayloads.size(), messages.size(), jsonReply);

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
                || normalized.contains("max_completion_tokens")
                // llama.cpp, also behind a proxy such as LiteLLM
                || normalized.contains("available context size");
    }

    /**
     * OpenAI answers an account without usable credit with HTTP 429 and
     * {@code insufficient_quota} as error code and type ("You exceeded your current quota, please
     * check your plan and billing details"). An ordinary rate limit is also HTTP 429, but with
     * {@code rate_limit_exceeded}, so the status alone decides nothing. OpenAI-compatible servers
     * that do not bill never send the marker.
     */
    @Override
    public boolean isCreditExhaustedError(Throwable error) {
        RestClientResponseException http = ProviderErrorResponse.httpError(error);
        if (http == null || !http.getStatusCode().is4xxClientError()) {
            return false;
        }
        JsonNode body = ProviderErrorResponse.errorObject(http);
        return "insufficient_quota".equals(ProviderErrorResponse.text(body, "code"))
                || "insufficient_quota".equals(ProviderErrorResponse.text(body, "type"));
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
        if (choice != null && "error".equals(choice.getFinishReason())) {
            // An in-band provider error (e.g. an upstream disconnect behind an OpenAI-compatible
            // gateway): fail the call with the provider's message instead of an empty answer.
            OpenAiResponse.Error error = choice.getError() != null ? choice.getError() : response.getError();
            String errorMessage = error != null && error.getMessage() != null ? error.getMessage() : "unknown provider error";
            log.warn("OpenAI API returned finish_reason=error: {}", errorMessage);
            throw new RestClientException("OpenAI-compatible provider returned an error: " + errorMessage);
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

    private OpenAiResponse executeRequest(OpenAiRequest request) {
        return restClient.post()
                .uri("/v1/chat/completions")
                .body(request)
                .retrieve()
                .body(OpenAiResponse.class);
    }
}
