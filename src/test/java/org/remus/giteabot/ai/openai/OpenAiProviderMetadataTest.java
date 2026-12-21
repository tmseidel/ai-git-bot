package org.remus.giteabot.ai.openai;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.TestRestClientBuilders;
import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.JsonReplyScope;
import org.remus.giteabot.ai.model.ModelFlavor;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.config.OpenAiProperties;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Wiring of the provider-level {@code chat_template_kwargs} setting into the
 * request body: the object is forwarded verbatim for the OpenAI-compatible
 * provider, and nothing is sent when the property is unset.
 */
class OpenAiProviderMetadataTest {

    private static final String OK = """
            {"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"ok"}}]}
            """;

    /**
     * The JSON is parsed (and validated) by {@code OpenAiProperties} at startup;
     * {@code OpenAiPropertiesTest} covers that. Here the parsed map is injected
     * directly, so this test only covers the provider-to-client wiring.
     */
    private static OpenAiProperties parsedProperties(Map<String, Object> kwargs) {
        OpenAiProperties properties = new OpenAiProperties();
        properties.setParsedChatTemplateKwargs(kwargs);
        return properties;
    }

    private static AiIntegration integration() {
        AiIntegration integration = new AiIntegration();
        integration.setName("qwen-vllm");
        integration.setProviderType(OpenAiProviderMetadata.PROVIDER_TYPE);
        integration.setApiUrl("http://localhost:8000");
        integration.setModel("qwen3-35b-a3b");
        integration.setMaxTokens(8192);
        return integration;
    }

    private static AiClient clientFor(Map<String, Object> kwargs,
                                     MockRestServiceServer[] serverHolder) {
        return clientFor(integration(), "local", kwargs, serverHolder);
    }

    private static AiClient clientFor(AiIntegration integration, String apiKey, Map<String, Object> kwargs,
                                     MockRestServiceServer[] serverHolder) {
        RestClient.Builder http = RestClient.builder();
        serverHolder[0] = MockRestServiceServer.bindTo(http).build();
        OpenAiProviderMetadata provider =
                new OpenAiProviderMetadata(TestRestClientBuilders.aiOf(http), parsedProperties(kwargs));
        return provider.createClient(provider.buildRestClient(integration, apiKey), integration);
    }

    /** A llama.cpp server behind the OpenAI provider: structured output on, native tools as given. */
    private static AiIntegration structuredOutput(boolean nativeTools) {
        AiIntegration integration = integration();
        integration.setStructuredOutputEnabled(true);
        integration.setEnableNativeToolCalling(nativeTools);
        return integration;
    }

    private static final ToolDescriptor PING = new ToolDescriptor("ping", "Pings the server.", null);

    @Test
    void forwardsChatTemplateKwargsVerbatim() {
        MockRestServiceServer[] server = new MockRestServiceServer[1];
        AiClient client = clientFor(Map.of("enable_thinking", false, "reasoning_effort", 2), server);
        server[0].expect(requestTo("http://localhost:8000/v1/chat/completions"))
                .andExpect(jsonPath("$.chat_template_kwargs.enable_thinking").value(false))
                .andExpect(jsonPath("$.chat_template_kwargs.reasoning_effort").value(2))
                .andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));

        client.chat(List.of(), "review this PR", List.of(), "You are a reviewer.", null);

        server[0].verify();
    }

    @Test
    void omitsChatTemplateKwargsWhenPropertyIsUnset() {
        MockRestServiceServer[] server = new MockRestServiceServer[1];
        AiClient client = clientFor(null, server);
        server[0].expect(requestTo("http://localhost:8000/v1/chat/completions"))
                .andExpect(jsonPath("$.chat_template_kwargs").doesNotExist())
                .andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));

        client.chat(List.of(), "review this PR", List.of(), "You are a reviewer.", null);

        server[0].verify();
    }

    @Test
    void structuredOutput_jsonCallWithoutNativeTools_sendsResponseFormatAndNoTools() {
        MockRestServiceServer[] server = new MockRestServiceServer[1];
        AiClient client = clientFor(structuredOutput(false), null, null, server);
        server[0].expect(requestTo("http://localhost:8000/v1/chat/completions"))
                .andExpect(jsonPath("$.response_format.type").value("json_object"))
                .andExpect(jsonPath("$.tools").doesNotExist())
                .andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));

        // The agents' legacy loop passes no descriptors once native tools are off.
        JsonReplyScope.expectJson(() -> client.chat(List.of(), "go", List.of(PING), "Respond with JSON.", null));

        server[0].verify();
    }

    @Test
    void structuredOutput_withNativeTools_sendsToolsAndNoResponseFormat() {
        MockRestServiceServer[] server = new MockRestServiceServer[1];
        AiClient client = clientFor(structuredOutput(true), null, null, server);
        server[0].expect(requestTo("http://localhost:8000/v1/chat/completions"))
                .andExpect(jsonPath("$.tools[0].function.name").value("ping"))
                .andExpect(jsonPath("$.response_format").doesNotExist())
                .andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));

        JsonReplyScope.expectJson(() -> client.chat(List.of(), "go", List.of(PING), "sys", null));

        server[0].verify();
    }

    @Test
    void structuredOutput_freeTextCall_sendsNoResponseFormat() {
        MockRestServiceServer[] server = new MockRestServiceServer[1];
        AiClient client = clientFor(structuredOutput(false), null, null, server);
        server[0].expect(requestTo("http://localhost:8000/v1/chat/completions"))
                .andExpect(jsonPath("$.response_format").doesNotExist())
                .andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));

        // A classic review: no JSON reply expected.
        client.chat(List.of(), "review this PR", List.of(), "You are a reviewer.", null);

        server[0].verify();
    }

    @Test
    void structuredOutputOff_jsonCall_sendsNoResponseFormat() {
        MockRestServiceServer[] server = new MockRestServiceServer[1];
        AiIntegration integration = integration();
        integration.setEnableNativeToolCalling(false);
        AiClient client = clientFor(integration, null, null, server);
        server[0].expect(requestTo("http://localhost:8000/v1/chat/completions"))
                .andExpect(jsonPath("$.response_format").doesNotExist())
                .andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));

        JsonReplyScope.expectJson(() -> client.chat(List.of(), "go", List.of(), "Respond with JSON.", null));

        server[0].verify();
    }

    @Test
    void blankApiKey_isAcceptedAndSendsNoAuthorizationHeader() {
        assertFalse(new OpenAiProviderMetadata(TestRestClientBuilders.aiFresh(), new OpenAiProperties())
                .requiresApiKey(), "local OpenAI-compatible servers run without a key");
        for (String blank : new String[]{null, "", "  "}) {
            MockRestServiceServer[] server = new MockRestServiceServer[1];
            AiClient client = clientFor(integration(), blank, null, server);
            server[0].expect(requestTo("http://localhost:8000/v1/chat/completions"))
                    .andExpect(headerDoesNotExist("Authorization"))
                    .andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));

            client.chat(List.of(), "hi", List.of(), "sys", null);

            server[0].verify();
        }
    }

    @Test
    void apiKey_isSentAsBearerToken() {
        MockRestServiceServer[] server = new MockRestServiceServer[1];
        AiClient client = clientFor(integration(), "sk-test", null, server);
        server[0].expect(requestTo("http://localhost:8000/v1/chat/completions"))
                .andExpect(header("Authorization", "Bearer sk-test"))
                .andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));

        client.chat(List.of(), "hi", List.of(), "sys", null);

        server[0].verify();
    }

    @Test
    void flavorsStayProviderShaped_onlyStandardAndNoReasoning() {
        OpenAiProperties properties = new OpenAiProperties();
        OpenAiProviderMetadata provider = new OpenAiProviderMetadata(TestRestClientBuilders.aiFresh(), properties);

        assertEquals(List.of("standard", "no_reasoning"),
                provider.getFlavors().stream().map(ModelFlavor::id).toList());
        assertInstanceOf(OpenAiClient.class,
                provider.createClient(RestClient.builder().build(), integration()));
    }
}
