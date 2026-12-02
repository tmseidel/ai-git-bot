package org.remus.giteabot.ai.google;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.ai.model.AiMessage;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.remus.giteabot.ai.AiClientFixtures.badRequest;
import static org.remus.giteabot.ai.AiClientFixtures.toolOnlyHistory;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GoogleAiClientTest {

    @Test
    void textOnlyTurn_sendsGeminiRequestAndExtractsText() {
        RestClient.Builder builder = RestClient.builder()
                .baseUrl("https://generativelanguage.googleapis.com")
                .defaultHeader("x-goog-api-key", "secret-key")
                .defaultHeader("Content-Type", "application/json");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GoogleAiClient client = new GoogleAiClient(builder.build(), "gemini-2.5-flash", 1024, true);

        server.expect(once(), requestTo("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("x-goog-api-key", "secret-key"))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.systemInstruction.parts[0].text").value("System prompt"))
                .andExpect(jsonPath("$.contents[0].role").value("user"))
                .andExpect(content().string(containsString("Please review this diff")))
                .andExpect(jsonPath("$.generationConfig.maxOutputTokens").value(1024))
                .andRespond(withSuccess("""
                        {
                          "candidates": [{"content": {"parts": [{"text": "Looks good."}]}}],
                          "usageMetadata": {"promptTokenCount": 10, "candidatesTokenCount": 3, "totalTokenCount": 13}
                        }
                        """, MediaType.APPLICATION_JSON));

        String result = client.chat(List.of(), "Please review this diff", List.of(), "System prompt", null).assistantText();

        assertEquals("Looks good.", result);
        server.verify();
    }

    @Test
    void chat_mapsAssistantRoleToGoogleModelRole() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://generativelanguage.googleapis.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GoogleAiClient client = new GoogleAiClient(builder.build(), "models/gemini-2.5-pro", 2048, true);

        server.expect(once(), requestTo("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:generateContent"))
                .andExpect(jsonPath("$.contents[0].role").value("user"))
                .andExpect(jsonPath("$.contents[0].parts[0].text").value("Hi"))
                .andExpect(jsonPath("$.contents[1].role").value("model"))
                .andExpect(jsonPath("$.contents[1].parts[0].text").value("Hello"))
                .andExpect(jsonPath("$.contents[2].role").value("user"))
                .andExpect(jsonPath("$.contents[2].parts[0].text").value("Question"))
                .andRespond(withSuccess("""
                        {"candidates": [{"content": {"parts": [{"text": "Answer"}]}}]}
                        """, MediaType.APPLICATION_JSON));

        String result = client.chat(
                List.of(
                        AiMessage.builder().role("user").content("Hi").build(),
                        AiMessage.builder().role("assistant").content("Hello").build()
                ),
                "Question", List.of(),
                "System", null).assistantText();

        assertEquals("Answer", result);
        server.verify();
    }

    @Test
    void isPromptTooLongError_detectsGeminiTokenLimitError() {
        HttpClientErrorException ex = badRequest(
                "{\"error\":{\"message\":\"Input token count exceeds the maximum number of tokens\"}}");

        assertTrue(createClient().isPromptTooLongError(ex));
    }

    @Test
    void chat_wrapsInvalidKeyErrorWithClearMessage() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://generativelanguage.googleapis.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GoogleAiClient client = new GoogleAiClient(builder.build(), "gemini-2.5-flash", 1024, true);

        server.expect(once(), requestTo("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"))
                .andRespond(withBadRequest().body("""
                        {"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT"}}
                        """).contentType(MediaType.APPLICATION_JSON));

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> client.chat(List.of(), "Question", List.of(), "System", null));

        assertTrue(ex.getMessage().contains("Google AI request failed"));
        assertTrue(ex.getMessage().contains("API key not valid"));
        assertFalse(ex.getMessage().contains("secret"));
        server.verify();
    }

    @Test
    void legacyRequest_namesTheToolCallsOfAToolOnlyTurn() {
        // Same replay, native tools off: the prompt-based shape has no place for the tool
        // exchange, but Gemini still rejects an empty text part.
        RestClient.Builder builder = RestClient.builder()
                .baseUrl("https://generativelanguage.googleapis.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        GoogleAiClient client = new GoogleAiClient(builder.build(), "gemini-2.5-flash", 1024, false);

        server.expect(once(), requestTo("https://generativelanguage.googleapis.com"
                        + "/v1beta/models/gemini-2.5-flash:generateContent"))
                .andExpect(jsonPath("$.contents[0].role").value("model"))
                .andExpect(jsonPath("$.contents[0].parts[0].text").value("[called cat]"))
                .andRespond(withSuccess("""
                        {"candidates": [{"content": {"parts": [{"text": "Answer"}]}}]}
                        """, MediaType.APPLICATION_JSON));

        client.chat(toolOnlyHistory(), "Answer now.", List.of(), "System", null);

        server.verify();
    }

    private GoogleAiClient createClient() {
        return new GoogleAiClient(RestClient.builder().build(), "gemini-2.5-flash", 1024, true);
    }

    @Test
    void supportsNativeTools_defaultsToTrue() {
        assertTrue(createClient().supportsNativeTools());
    }

    @Test
    void supportsNativeTools_canBeDisabled() {
        GoogleAiClient client = new GoogleAiClient(RestClient.builder().build(),
                "gemini-2.5-flash", 1024,  false);
        assertFalse(client.supportsNativeTools());
    }
}
