package org.remus.giteabot.ai;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.remus.giteabot.config.AiUsageProperties;
import org.springframework.web.client.HttpClientErrorException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AbstractAiClientTest {

    @Test
    void resolvePrompt_appliesTheDefaultOnlyWhenNoneIsGiven() {
        TestAiClient client = new TestAiClient("test-model", 1024);

        assertEquals("Custom prompt", client.resolvePrompt("Custom prompt"));
        assertEquals(AbstractAiClient.DEFAULT_SYSTEM_PROMPT, client.resolvePrompt(null));
        assertEquals(AbstractAiClient.DEFAULT_SYSTEM_PROMPT, client.resolvePrompt(" "));
    }

    @Test
    void resolveMaxTokens_usesTheCallersBudgetOrTheIntegrations() {
        TestAiClient client = new TestAiClient("test-model", 1024);

        assertEquals(64, client.resolveMaxTokens(64));
        assertEquals(1024, client.resolveMaxTokens(null));
        assertEquals(1024, client.resolveMaxTokens(0));
    }

    @Test
    void reportUsage_doesNotSerializeRawPayloadsWhenDisabled() {
        RecordingRecorder recorder = new RecordingRecorder();
        TestAiClient client = new TestAiClient("test-model", 1024);
        client.setUsageProperties(new AiUsageProperties());
        client.setAuditRecorder(recorder);

        client.reportUsageForTest(100L, 50L, 0L, 0L, "request", "response");

        assertNull(recorder.rawRequest);
        assertNull(recorder.rawResponse);
    }

    @Test
    void reportUsage_serializesRawPayloadsWhenEnabled() {
        RecordingRecorder recorder = new RecordingRecorder();
        TestAiClient client = new TestAiClient("test-model", 1024);
        AiUsageProperties properties = new AiUsageProperties();
        properties.setRawPayloadsEnabled(true);
        client.setUsageProperties(properties);
        client.setAuditRecorder(recorder);

        client.reportUsageForTest(100L, 50L, 0L, 0L, "request", "response");

        assertNotNull(recorder.rawRequest);
        assertTrue(recorder.rawRequest.contains("request"));
        assertNotNull(recorder.rawResponse);
        assertTrue(recorder.rawResponse.contains("response"));
    }

    /**
     * Concrete test implementation of AbstractAiClient.
     */
    static class TestAiClient extends AbstractAiClient {

        TestAiClient(String model, int maxTokens) {
            super(model, maxTokens);
        }

        void reportUsageForTest(Number inputTokens, Number outputTokens,
                                Number cacheCreationInputTokens, Number cacheReadInputTokens,
                                Object rawRequest, Object rawResponse) {
            reportUsage(inputTokens, outputTokens, cacheCreationInputTokens, cacheReadInputTokens,
                    rawRequest, rawResponse);
        }

        @Override
        public ChatTurn chat(List<AiMessage> conversationHistory, String newUserMessage,
                             List<ToolDescriptor> tools, String systemPrompt, Integer maxTokensOverride) {
            return ChatTurn.text("mock chat response");
        }

        @Override
        public boolean isPromptTooLongError(HttpClientErrorException e) {
            return false;
        }
    }

    private static class RecordingRecorder implements AiAuditRecorder {
        long inputTokens;
        long outputTokens;
        String rawRequest;
        String rawResponse;

        @Override
        public void recordUsage(long inputTokens, long outputTokens,
                                long cacheCreationInputTokens, long cacheReadInputTokens,
                                String rawRequest, String rawResponse) {
            this.inputTokens = inputTokens;
            this.outputTokens = outputTokens;
            this.rawRequest = rawRequest;
            this.rawResponse = rawResponse;
        }

    }
}
