package org.remus.giteabot.ai.openai;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.AiProviderMetadata;
import org.remus.giteabot.ai.AiRestClientBuilders;
import org.remus.giteabot.ai.model.AiProviderType;
import org.remus.giteabot.ai.model.ModelFlavor;
import org.remus.giteabot.config.OpenAiProperties;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Locale;

/**
 * Metadata and factory for OpenAI API integration.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OpenAiProviderMetadata implements AiProviderMetadata {

    public static final AiProviderType PROVIDER_TYPE = AiProviderType.OPENAI;
    public static final String DEFAULT_API_URL = "https://api.openai.com";
    public static final List<String> SUGGESTED_MODELS = List.of(
            "gpt-6.2-astra",
            "gpt-6.2-sol",
            "gpt-6.1-terra",
            "gpt-6-luna"
    );

    private final AiRestClientBuilders restClientBuilders;
    /** Provider-scoped request settings; {@code chat_template_kwargs} lives there. */
    private final OpenAiProperties openAiProperties;

    @Override
    public AiProviderType getProviderType() {
        return PROVIDER_TYPE;
    }

    @Override
    public String getDefaultApiUrl() {
        return DEFAULT_API_URL;
    }

    @Override
    public List<String> getSuggestedModels() {
        return SUGGESTED_MODELS;
    }

    /**
     * {@code false}: local OpenAI-compatible servers (llama.cpp, vLLM) usually run without a
     * key. The hosted OpenAI API still needs one and answers HTTP 401 without it.
     */
    @Override
    public boolean requiresApiKey() {
        return false;
    }

    /** Sends {@code Authorization: Bearer <key>} only when a key is configured. */
    @Override
    public RestClient buildRestClient(AiIntegration integration, String decryptedApiKey) {
        RestClient.Builder builder = restClientBuilders.builder()
                .baseUrl(integration.getApiUrl())
                .defaultHeader("Content-Type", "application/json");
        if (decryptedApiKey != null && !decryptedApiKey.isBlank()) {
            builder.defaultHeader("Authorization", "Bearer " + decryptedApiKey);
        }
        return builder.build();
    }

    @Override
    public List<ModelFlavor> getFlavors() {
        // Stamp this provider's type into each flavor so the id is globally
        // unique (e.g. "openai/no_reasoning") and never collides with another
        // provider's "standard"/"no_reasoning".
        return OpenAiFlavor.modelFlavors(PROVIDER_TYPE);
    }

    @Override
    public AiClient createClient(RestClient restClient, AiIntegration integration) {
        String rawFlavor = integration.getModelFlavor();
        String storedFlavor = (rawFlavor == null || rawFlavor.isBlank())
                ? null
                : rawFlavor.trim().toLowerCase(Locale.ROOT);
        OpenAiFlavor flavor = OpenAiFlavor.fromId(storedFlavor);
        // A blank or unknown value degrades to 'standard' silently; only a
        // non-blank value that we do not recognize is worth flagging.
        if (storedFlavor != null && !OpenAiFlavor.STANDARD.getId().equals(storedFlavor)
                && flavor == OpenAiFlavor.STANDARD) {
            log.warn("Unknown model flavor '{}' for OpenAI integration '{}'; using 'standard'",
                    rawFlavor, integration.getName());
        }
        return new OpenAiClient(
                restClient,
                integration.getModel(),
                integration.getMaxTokens(),
                !integration.isUseLegacyToolCalling(),
                flavor,
                openAiProperties.getParsedChatTemplateKwargs(),
                integration.isStructuredOutputEnabled()
        );
    }
}
