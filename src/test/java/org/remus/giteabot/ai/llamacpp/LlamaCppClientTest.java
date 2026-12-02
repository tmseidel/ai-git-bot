package org.remus.giteabot.ai.llamacpp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.remus.giteabot.ai.AiClientFixtures.badRequest;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class LlamaCppClientTest {

    private LlamaCppClient createClient() {
        RestClient restClient = RestClient.builder().baseUrl("http://localhost").build();
        return new LlamaCppClient(restClient, "qwen2.5-coder-7b-instruct", 4096);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"error\":\"context length exceeded\"}",
            "{\"error\":\"input is too long\"}",
            "{\"error\":\"maximum context size reached\"}",
            "{\"error\":\"token limit exceeded\"}",
            "{\"error\":\"prompt exceeds model capacity\"}"
    })
    void isPromptTooLongError_detectsContextOverflowErrors(String body) {
        assertTrue(createClient().isPromptTooLongError(badRequest(body)));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "{\"error\":\"model not found\"}")
    void isPromptTooLongError_ignoresUnrelatedErrorsAndMissingBody(String body) {
        assertFalse(createClient().isPromptTooLongError(badRequest(body)));
    }

    @Test
    void reviewRequestUsesConfiguredModelForRouterMode() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://provider.example");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://provider.example/v1/completions"))
                .andExpect(jsonPath("$.model").value("configured-router-model"))
                .andRespond(withSuccess("data: {\"choices\":[{\"text\":\"Review\",\"finish_reason\":\"stop\"}]}\n",
                        MediaType.TEXT_EVENT_STREAM));

        LlamaCppClient client = new LlamaCppClient(builder.build(), "configured-router-model", 128);

        assertEquals("Review", client.submitReviewPrompt("review", null, "change"));
        server.verify();
    }

    @Test
    void typedTurnKeepsChatMlGrammarAndTokenOverrideWithoutAdvertisingTools() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://provider.example");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://provider.example/v1/completions"))
                .andExpect(jsonPath("$.prompt").value("""
                        <|im_start|>system
                        Output JSON<|im_end|>
                        <|im_start|>user
                        Earlier question<|im_end|>
                        <|im_start|>assistant
                        Earlier response<|im_end|>
                        <|im_start|>user
                        Continue<|im_end|>
                        <|im_start|>assistant
                        """))
                .andExpect(jsonPath("$.model").value("router-model"))
                .andExpect(jsonPath("$.max_tokens").value(64))
                .andExpect(jsonPath("$.stream").value(true))
                .andExpect(jsonPath("$.stream_options.include_usage").value(true))
                .andExpect(jsonPath("$.grammar").isNotEmpty())
                .andExpect(jsonPath("$.tools").doesNotExist())
                .andRespond(withSuccess("data: {\"choices\":[{\"text\":\"{}\",\"finish_reason\":\"stop\"}],"
                                + "\"usage\":{\"prompt_tokens\":2,\"completion_tokens\":2}}\n",
                        MediaType.TEXT_EVENT_STREAM));
        LlamaCppClient client = new LlamaCppClient(builder.build(), "test-model", 128);
        List<AiMessage> history = List.of(
                AiMessage.builder().role("user").content("Earlier question").build(),
                AiMessage.builder().role("assistant").content("Earlier response").build());

        ChatTurn turn = client.chatWithTools(history, "Continue",
                List.of(new ToolDescriptor("lookup", "Read context", null)), "Output JSON", "router-model", 64);

        assertFalse(client.supportsNativeTools());
        assertTrue(turn.toolCalls().isEmpty());
        assertEquals(StopReason.END_TURN, turn.stopReason());
        assertEquals("{}", turn.assistantText());
        server.verify();
    }

}
