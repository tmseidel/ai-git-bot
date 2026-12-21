package org.remus.giteabot.ai.llamacpp;

import lombok.RequiredArgsConstructor;
import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.AiProviderMetadata;
import org.remus.giteabot.ai.AiRestClientBuilders;
import org.remus.giteabot.ai.model.AiProviderType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;

/**
 * Metadata and factory for llama.cpp server integration.
 *
 * @deprecated llama.cpp's OpenAI-compatible server is served by the OpenAI provider (API key
 * empty, native tool calling on or structured output on, see {@code doc/LLAMACPP.md}). Existing
 * {@code LLAMACPP} integrations keep running; the provider is no longer offered for new ones and
 * will be removed in a later release (#440).
 */
@Deprecated(forRemoval = true)
@Component
@RequiredArgsConstructor
public class LlamaCppProviderMetadata implements AiProviderMetadata {

    public static final AiProviderType PROVIDER_TYPE = AiProviderType.LLAMACPP;
    public static final String DEFAULT_API_URL = "http://localhost:8081";

    /**
     * llama.cpp models are user-configured (loaded via server args),
     * so we don't provide suggested models.
     */
    public static final List<String> SUGGESTED_MODELS = List.of();

    private final AiRestClientBuilders restClientBuilders;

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

    @Override
    public boolean requiresApiKey() {
        return false;
    }

    @Override
    public boolean isDeprecated() {
        return true;
    }

    @Override
    public RestClient buildRestClient(AiIntegration integration, String decryptedApiKey) {
        return restClientBuilders.builder()
                .baseUrl(integration.getApiUrl())
                .defaultHeader("Content-Type", "application/json")
                .build();
    }

    @Override
    public AiClient createClient(RestClient restClient, AiIntegration integration) {
        return new LlamaCppClient(
                restClient,
                integration.getModel(),
                integration.getMaxTokens()
        );
    }
}
