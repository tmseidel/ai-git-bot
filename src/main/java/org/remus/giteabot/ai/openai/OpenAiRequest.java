package org.remus.giteabot.ai.openai;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * Chat-Completions request payload (OpenAI flavour). Tool-related fields
 * (Step 6) are only emitted when the caller populated {@link #tools}.
 */
@Data
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class OpenAiRequest {

    private String model;

    @JsonProperty("max_completion_tokens")
    private int maxTokens;

    /**
     * Sent only when the provider requires it. Some gateway front-ends inject
     * a default {@code reasoning_effort} value; for models such as
     * {@code gpt-6-luna} the Chat Completions API then rejects function tools
     * unless {@code reasoning_effort} is explicitly {@code "none"}. Set via the
     * integration's model flavor — see {@link OpenAiFlavor} — which is resolved
     * in {@code OpenAiProviderMetadata#createClient} and handed to
     * {@code OpenAiClient} so this field is populated only when the
     * {@code no_reasoning} flavor is selected.
     */
    @JsonProperty("reasoning_effort")
    private String reasoningEffort;

    /**
     * Provider-side chat template switches, sent verbatim as
     * {@code chat_template_kwargs}. vLLM hands these to the model's Jinja chat
     * template, so they override the server's
     * {@code --default-chat-template-kwargs} for this one request — that is how
     * a review bot asks for {@code enable_thinking=false} (or a lower
     * {@code reasoning_effort}) on an endpoint another client uses as a
     * full-effort code agent.
     */
    @JsonProperty("chat_template_kwargs")
    private Map<String, Object> chatTemplateKwargs;

    private List<Message> messages;

    /** Tool definitions advertised to the model (function calling, Step 6). */
    private List<Tool> tools;

    /**
     * Output constraint, e.g. {@code {"type": "json_object"}}. Set only on calls that expect a
     * JSON reply and advertise no tools (llama.cpp rejects constrained output next to tools).
     */
    @JsonProperty("response_format")
    private ResponseFormat responseFormat;

    @Data
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ResponseFormat {
        /** A JSON object of any shape: what every legacy JSON contract of the agents needs. */
        public static final ResponseFormat JSON_OBJECT = ResponseFormat.builder().type("json_object").build();

        private String type;
    }

    @Data
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Message {
        private String role;
        /** Plain assistant/user/system text. */
        private String content;

        /** Assistant turns may carry tool_calls instead of (or in addition to) content. */
        @JsonProperty("tool_calls")
        private List<ToolCallPayload> toolCalls;

        /** Required on tool-role messages: the call id this result belongs to. */
        @JsonProperty("tool_call_id")
        private String toolCallId;

        /** Optional: explicit name of the tool whose result this message carries. */
        private String name;
    }

    @Data
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Tool {
        /** Always {@code "function"} for current OpenAI tools. */
        @Builder.Default
        private String type = "function";
        private Function function;
    }

    @Data
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Function {
        private String name;
        private String description;
        /**
         * JSON-Schema for the function's parameters. Typed as {@code Object} so
         * the field works with whichever {@code JsonNode} flavour
         * (Jackson 2 / 3) the rest of the project uses; Jackson serializes the
         * underlying tree node correctly either way.
         */
        private Object parameters;
    }

    @Data
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ToolCallPayload {
        private String id;
        @Builder.Default
        private String type = "function";
        private FunctionCall function;
    }

    @Data
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class FunctionCall {
        private String name;
        /** Stringified JSON, per OpenAI's spec. */
        private String arguments;
    }
}


