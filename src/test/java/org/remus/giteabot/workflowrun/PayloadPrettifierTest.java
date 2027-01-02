package org.remus.giteabot.workflowrun;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.remus.giteabot.agent.shared.AgentJackson;
import org.remus.giteabot.ai.anthropic.AnthropicRequest;
import org.remus.giteabot.ai.anthropic.AnthropicResponse;
import org.remus.giteabot.ai.google.GoogleAiResponse;
import org.remus.giteabot.ai.ollama.OllamaResponse;
import org.remus.giteabot.ai.openai.OpenAiRequest;
import org.remus.giteabot.ai.openai.OpenAiResponse;
import org.remus.giteabot.aiusage.model.AiUsageRawPayload;
import org.remus.giteabot.workflowrun.model.PrettyMessage;
import org.remus.giteabot.workflowrun.model.PrettyMessage.Kind;
import org.remus.giteabot.workflowrun.model.PrettyMessage.Part;
import org.remus.giteabot.workflowrun.model.PrettyMessage.Role;
import org.remus.giteabot.workflowrun.model.PrettyPayload;
import org.remus.giteabot.workflowrun.model.PrettyPayload.State;
import org.remus.giteabot.workflowrun.model.PrettyPayloads;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Pretty view's reading of stored payloads (#788). Requests are built with the providers' own
 * request types and responses read into their response types and written back, exactly as
 * {@code AbstractAiClient.serializeForAudit} stores them.
 */
class PayloadPrettifierTest {

    private static final int LIMIT = 65_535;

    private static String stored(Object dto) {
        return AgentJackson.mapper().writeValueAsString(dto);
    }

    private static String storedResponse(String providerJson, Class<?> type) {
        return stored(AgentJackson.mapper().readValue(providerJson, type));
    }

    private static List<Role> roles(PrettyPayload payload) {
        return payload.messages().stream().map(PrettyMessage::role).toList();
    }

    @Nested
    class Anthropic {

        @Test
        void requestShowsSystemToolsAndTheConversationWithToolCallsAndResults() {
            AnthropicRequest request = AnthropicRequest.builder()
                    .model("claude-sonnet-4-5").maxTokens(8192)
                    .system(List.of(AnthropicRequest.ContentBlock.builder().type("text").text("You review code.").build()))
                    .tools(List.of(AnthropicRequest.Tool.builder().name("read-file").description("Reads a file.")
                            .inputSchema(Map.of("type", "object")).build()))
                    .messages(List.of(
                            AnthropicRequest.Message.builder().role("user").content("Review PR #142.").build(),
                            AnthropicRequest.Message.builder().role("assistant").content(List.of(
                                    AnthropicRequest.ContentBlock.builder().type("text").text("Reading the handler.").build(),
                                    AnthropicRequest.ContentBlock.builder().type("tool_use").id("toolu_01").name("read-file")
                                            .input(Map.of("path", "Handler.java")).build())).build(),
                            AnthropicRequest.Message.builder().role("user").content(List.of(
                                    AnthropicRequest.ContentBlock.builder().type("tool_result").toolUseId("toolu_01")
                                            .content("class Handler {}").build())).build()))
                    .build();

            PrettyPayload pretty = PayloadPrettifier.request(stored(request), LIMIT);

            assertThat(pretty.state()).isEqualTo(State.OK);
            assertThat(pretty.model()).isEqualTo("claude-sonnet-4-5");
            assertThat(pretty.maxTokens()).isEqualTo(8192);
            assertThat(pretty.systemPrompt()).isEqualTo("You review code.");
            assertThat(pretty.tools()).containsExactly(new PrettyPayload.Tool("read-file", "Reads a file."));
            assertThat(roles(pretty)).containsExactly(Role.USER, Role.ASSISTANT, Role.TOOL);
            assertThat(pretty.messages().get(1).parts()).extracting(Part::kind).containsExactly(Kind.TEXT, Kind.TOOL_CALL);
            assertThat(pretty.messages().get(1).parts().get(1).name()).isEqualTo("read-file");
            assertThat(pretty.messages().get(1).parts().get(1).text()).contains("\"path\" : \"Handler.java\"");
            assertThat(pretty.latest().parts()).containsExactly(new Part(Kind.TOOL_RESULT, "read-file", "class Handler {}"));
            assertThat(pretty.history()).hasSize(2);
        }

        @Test
        void responseShowsTheOutputTextToolCallsAndStopReason() {
            String stored = storedResponse("""
                    {"id":"msg_1","type":"message","role":"assistant","model":"claude-sonnet-4-5",
                     "content":[{"type":"text","text":"Checking OrderService."},
                                {"type":"tool_use","id":"toolu_03","name":"read-file","input":{"path":"OrderService.java"}}],
                     "stop_reason":"tool_use","usage":{"input_tokens":10,"output_tokens":5}}
                    """, AnthropicResponse.class);

            PrettyPayload pretty = PayloadPrettifier.response(stored, LIMIT);

            assertThat(pretty.state()).isEqualTo(State.OK);
            assertThat(pretty.stopReason()).isEqualTo("tool_use");
            assertThat(pretty.model()).isEqualTo("claude-sonnet-4-5");
            assertThat(pretty.latest().role()).isEqualTo(Role.ASSISTANT);
            assertThat(pretty.latest().parts()).extracting(Part::kind).containsExactly(Kind.TEXT, Kind.TOOL_CALL);
            assertThat(pretty.latest().toolCallCount()).isEqualTo(1);
        }
    }

    @Nested
    class OpenAiStyle {

        @Test
        void requestTakesTheSystemMessageAndNamesToolResultsByTheirCall() {
            OpenAiRequest request = OpenAiRequest.builder().model("gpt-5").maxTokens(4096)
                    .tools(List.of(OpenAiRequest.Tool.builder().function(OpenAiRequest.Function.builder()
                            .name("search-code").description("Searches the code.").build()).build()))
                    .messages(List.of(
                            OpenAiRequest.Message.builder().role("system").content("You review code.").build(),
                            OpenAiRequest.Message.builder().role("user").content("Review PR #7.").build(),
                            OpenAiRequest.Message.builder().role("assistant").toolCalls(List.of(
                                    OpenAiRequest.ToolCallPayload.builder().id("call_1").function(OpenAiRequest.FunctionCall.builder()
                                            .name("search-code").arguments("{\"pattern\":\"markPaid\"}").build()).build())).build(),
                            OpenAiRequest.Message.builder().role("tool").toolCallId("call_1").content("OrderService.java:88").build()))
                    .build();

            PrettyPayload pretty = PayloadPrettifier.request(stored(request), LIMIT);

            assertThat(pretty.systemPrompt()).isEqualTo("You review code.");
            assertThat(pretty.maxTokens()).isEqualTo(4096);
            assertThat(pretty.tools()).containsExactly(new PrettyPayload.Tool("search-code", "Searches the code."));
            assertThat(roles(pretty)).containsExactly(Role.USER, Role.ASSISTANT, Role.TOOL);
            Part call = pretty.messages().get(1).parts().getFirst();
            assertThat(call.kind()).isEqualTo(Kind.TOOL_CALL);
            assertThat(call.text()).as("arguments are indented").contains("\"pattern\" : \"markPaid\"");
            assertThat(pretty.latest().parts()).containsExactly(new Part(Kind.TOOL_RESULT, "search-code", "OrderService.java:88"));
        }

        @Test
        void responseReadsTheFirstChoice() {
            String stored = storedResponse("""
                    {"id":"c1","model":"gpt-5","choices":[{"index":0,"finish_reason":"tool_calls",
                      "message":{"role":"assistant","content":"Looking.","tool_calls":[
                        {"id":"call_2","type":"function","function":{"name":"read-file","arguments":"{\\"path\\":\\"a\\"}"}}]}}]}
                    """, OpenAiResponse.class);

            PrettyPayload pretty = PayloadPrettifier.response(stored, LIMIT);

            assertThat(pretty.stopReason()).isEqualTo("tool_calls");
            assertThat(pretty.latest().parts()).extracting(Part::kind).containsExactly(Kind.TEXT, Kind.TOOL_CALL);
            assertThat(pretty.latest().parts().get(1).name()).isEqualTo("read-file");
        }

        @Test
        void ollamaRequestAndResponseWithArgumentObjects() {
            String request = """
                    {"model":"qwen3","stream":true,"options":{"num_predict":2048},
                     "messages":[{"role":"system","content":"Be brief."},{"role":"user","content":"Hi"},
                       {"role":"assistant","content":"","tool_calls":[{"function":{"name":"list-directory","arguments":{"path":"src"}}}]},
                       {"role":"tool","content":"main/"}],
                     "tools":[{"type":"function","function":{"name":"list-directory","description":"Lists."}}]}
                    """;
            String response = storedResponse("""
                    {"model":"qwen3","created_at":"2026-12-31T10:00:00Z","done":true,"done_reason":"stop",
                     "message":{"role":"assistant","content":"Done."}}
                    """, OllamaResponse.class);

            PrettyPayloads pretty = PayloadPrettifier.prettify(new AiUsageRawPayload(request, response), LIMIT);

            assertThat(pretty.request().maxTokens()).isEqualTo(2048);
            assertThat(pretty.request().systemPrompt()).isEqualTo("Be brief.");
            assertThat(roles(pretty.request())).containsExactly(Role.USER, Role.ASSISTANT, Role.TOOL);
            assertThat(pretty.request().messages().get(1).parts().getFirst().text()).contains("\"path\" : \"src\"");
            assertThat(pretty.request().latest().parts().getFirst().kind()).isEqualTo(Kind.TOOL_RESULT);
            assertThat(pretty.response().stopReason()).isEqualTo("stop");
            assertThat(pretty.response().latest().parts()).containsExactly(new Part(Kind.TEXT, null, "Done."));
        }

        @Test
        void legacyToolEnvelopesStayText() {
            String request = """
                    {"model":"m","messages":[{"role":"assistant","content":"{\\"runTools\\":[{\\"tool\\":\\"read-file\\"}]}"}]}
                    """;

            PrettyPayload pretty = PayloadPrettifier.request(request, LIMIT);

            assertThat(pretty.latest().parts()).extracting(Part::kind).containsExactly(Kind.TEXT);
            assertThat(pretty.latest().parts().getFirst().text()).contains("runTools");
        }
    }

    @Nested
    class Google {

        @Test
        void requestAndResponseWithFunctionCallsAndResponses() {
            String request = """
                    {"systemInstruction":{"parts":[{"text":"You review code."}]},
                     "contents":[{"role":"user","parts":[{"text":"Review it."}]},
                       {"role":"model","parts":[{"functionCall":{"name":"read-file","args":{"path":"a.py"}}}]},
                       {"role":"user","parts":[{"functionResponse":{"name":"read-file","response":{"content":"print(1)"}}}]}],
                     "generationConfig":{"maxOutputTokens":1024},
                     "tools":[{"functionDeclarations":[{"name":"read-file","description":"Reads."}]}]}
                    """;
            String response = storedResponse("""
                    {"candidates":[{"content":{"role":"model","parts":[{"text":"Looks fine."}]},"finishReason":"STOP"}],
                     "usageMetadata":{"promptTokenCount":10,"candidatesTokenCount":3}}
                    """, GoogleAiResponse.class);

            PrettyPayload req = PayloadPrettifier.request(request, LIMIT);
            PrettyPayload res = PayloadPrettifier.response(response, LIMIT);

            assertThat(req.systemPrompt()).isEqualTo("You review code.");
            assertThat(req.maxTokens()).isEqualTo(1024);
            assertThat(req.tools()).containsExactly(new PrettyPayload.Tool("read-file", "Reads."));
            assertThat(roles(req)).containsExactly(Role.USER, Role.ASSISTANT, Role.TOOL);
            assertThat(req.latest().parts().getFirst().name()).isEqualTo("read-file");
            assertThat(req.latest().parts().getFirst().text()).contains("print(1)");
            assertThat(res.stopReason()).isEqualTo("STOP");
            assertThat(res.latest().parts()).containsExactly(new Part(Kind.TEXT, null, "Looks fine."));
        }
    }

    @Nested
    class LlamaCpp {

        @Test
        void chatMlPromptIsSplitIntoMessagesWithoutTheGenerationPrompt() {
            String prompt = "<|im_start|>system\nYou review code.<|im_end|>\n"
                    + "<|im_start|>user\nReview it.<|im_end|>\n"
                    + "<|im_start|>assistant\nLooking.<|im_end|>\n"
                    + "<|im_start|>user\nGo on.<|im_end|>\n"
                    + "<|im_start|>assistant\n";
            String request = stored(Map.of("model", "local", "prompt", prompt, "max_tokens", 512));
            String response = """
                    {"model":"local","choices":[{"text":"All good.","finish_reason":"stop"}]}
                    """;

            PrettyPayload req = PayloadPrettifier.request(request, LIMIT);
            PrettyPayload res = PayloadPrettifier.response(response, LIMIT);

            assertThat(req.systemPrompt()).isEqualTo("You review code.");
            assertThat(req.maxTokens()).isEqualTo(512);
            assertThat(roles(req)).containsExactly(Role.USER, Role.ASSISTANT, Role.USER);
            assertThat(req.latest().parts()).containsExactly(new Part(Kind.TEXT, null, "Go on."));
            assertThat(res.stopReason()).isEqualTo("stop");
            assertThat(res.latest().parts()).containsExactly(new Part(Kind.TEXT, null, "All good."));
        }
    }

    @Nested
    class Unreadable {

        private static final String VALID = "{\"model\":\"m\",\"messages\":[{\"role\":\"user\",\"content\":\"hello world\"}]}";

        @Test
        void textCutAtTheLengthLimitIsTruncated() {
            String cut = VALID.substring(0, 30);

            assertThat(PayloadPrettifier.request(cut, 30).state()).isEqualTo(State.TRUNCATED);
            assertThat(PayloadPrettifier.response(cut, 30).state()).isEqualTo(State.TRUNCATED);
        }

        @Test
        void brokenTextShorterThanTheLimitOrWithoutLimitIsUnrecognised() {
            String cut = VALID.substring(0, 30);

            assertThat(PayloadPrettifier.request(cut, 31).state()).isEqualTo(State.UNRECOGNISED);
            assertThat(PayloadPrettifier.request(cut, 0).state()).isEqualTo(State.UNRECOGNISED);
        }

        @Test
        void validJsonAtTheLimitIsRead() {
            assertThat(PayloadPrettifier.request(VALID, VALID.length()).state()).isEqualTo(State.OK);
        }

        @Test
        void unknownShapesAreUnrecognised() {
            assertThat(PayloadPrettifier.request("{\"input\":\"x\"}", LIMIT).state()).isEqualTo(State.UNRECOGNISED);
            assertThat(PayloadPrettifier.response("{\"output\":\"x\"}", LIMIT).state()).isEqualTo(State.UNRECOGNISED);
            assertThat(PayloadPrettifier.request("[1,2]", LIMIT).state()).isEqualTo(State.UNRECOGNISED);
            assertThat(PayloadPrettifier.response("plain text", LIMIT).state()).isEqualTo(State.UNRECOGNISED);
        }

        @Test
        void missingPayloadsAreAbsent() {
            PrettyPayloads pretty = PayloadPrettifier.prettify(new AiUsageRawPayload(null, " "), LIMIT);

            assertThat(pretty.request().state()).isEqualTo(State.ABSENT);
            assertThat(pretty.response().state()).isEqualTo(State.ABSENT);
        }
    }
}
