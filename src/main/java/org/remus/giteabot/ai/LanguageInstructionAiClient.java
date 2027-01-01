package org.remus.giteabot.ai;

import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.springframework.web.client.HttpClientErrorException;

import java.util.List;

/**
 * Decorator that appends a bot's response-language instruction (#680) to the system prompt of
 * every call. Applied once per bot where its client is obtained, so every agent and workflow of
 * that bot writes in the configured language without each of them knowing about it. A bot without
 * a language gets the undecorated client, so its prompts stay byte-identical.
 */
public class LanguageInstructionAiClient implements AiClient {

    private final AiClient delegate;
    private final String instruction;

    public LanguageInstructionAiClient(AiClient delegate, String instruction) {
        this.delegate = delegate;
        this.instruction = instruction;
    }

    @Override
    public ChatTurn chat(List<AiMessage> conversationHistory,
                         String newUserMessage,
                         List<ToolDescriptor> tools,
                         String systemPrompt,
                         Integer maxTokensOverride) {
        return delegate.chat(conversationHistory, newUserMessage, tools, withInstruction(systemPrompt),
                maxTokensOverride);
    }

    String withInstruction(String systemPrompt) {
        if (systemPrompt == null || systemPrompt.isBlank()) {
            return instruction;
        }
        return systemPrompt.stripTrailing() + "\n\n" + instruction;
    }

    @Override
    public int contextWindowTokens() {
        return delegate.contextWindowTokens();
    }

    @Override
    public boolean supportsNativeTools() {
        return delegate.supportsNativeTools();
    }

    @Override
    public boolean isPromptTooLongError(HttpClientErrorException e) {
        return delegate.isPromptTooLongError(e);
    }

    @Override
    public boolean isProviderUnavailableError(Throwable error) {
        return delegate.isProviderUnavailableError(error);
    }

    @Override
    public boolean isCreditExhaustedError(Throwable error) {
        return delegate.isCreditExhaustedError(error);
    }
}
