package org.remus.giteabot.ai.ollama;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.remus.giteabot.ai.AiClientFixtures.badRequest;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OllamaClientTest {

    private OllamaClient createClient() {
        RestClient restClient = mock(RestClient.class);
        return new OllamaClient(restClient, "llama3.2:1b", 1024, true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"error\":\"input is too long\"}", "{\"error\":\"exceeds context length\"}"})
    void isPromptTooLongError_detectsContextOverflowErrors(String body) {
        assertTrue(createClient().isPromptTooLongError(badRequest(body)));
    }

    @Test
    void isPromptTooLongError_ignoresUnrelatedErrors() {
        assertFalse(createClient().isPromptTooLongError(badRequest("{\"error\":\"model not found\"}")));
    }

    @Test
    void supportsNativeTools_defaultsToTrue() {
        assertTrue(createClient().supportsNativeTools());
    }

    @Test
    void supportsNativeTools_canBeDisabled() {
        OllamaClient client = new OllamaClient(mock(RestClient.class),
                "llama3.2:1b", 1024, false);
        assertFalse(client.supportsNativeTools());
    }

    @ParameterizedTest
    @CsvSource({"review, 128", "chat-default, 128", "chat-override, 8", "native, 8", "text-turn, 8", "forced-legacy, 8"})
    void completionLimitUsesOllamaWireName(String path, int expectedLimit) {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://provider.example");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://provider.example/api/chat"))
                .andExpect(jsonPath("$.options.num_predict").value(expectedLimit))
                .andExpect(jsonPath("$.options.numPredict").doesNotExist())
                .andRespond(withSuccess("""
                        {"message":{"content":"OK"},"done":true,"done_reason":"stop","prompt_eval_count":10,"eval_count":1}
                        """, MediaType.APPLICATION_NDJSON));
        OllamaClient client = new OllamaClient(builder.build(), "test-model", 128, !"forced-legacy".equals(path));

        switch (path) {
            case "review" -> client.submitReviewPrompt("sys", null, "Review");
            case "chat-default" -> client.chat(List.of(), "Review", "sys", null);
            case "chat-override" -> client.chat(List.of(), "Review", "sys", null, 8);
            case "text-turn" -> client.chatWithTools(List.of(), "Review", List.of(), "sys", null, 8);
            default -> client.chatWithTools(List.of(), "Review",
                    List.of(new ToolDescriptor("cat", "Read a file", null)), "sys", null, 8);
        }

        server.verify();
    }

}
