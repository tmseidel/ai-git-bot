package org.remus.giteabot.ai;

import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.ai.model.AiProviderType;
import org.remus.giteabot.ai.model.ModelFlavor;
import org.springframework.web.client.RestClient;

import java.util.List;

/**
 * Metadata and factory interface for AI provider integrations.
 * Each AI provider (Anthropic, OpenAI, Ollama, llama.cpp) implements this interface
 * to define its type, default configuration, and how to build its client.
 */
public interface AiProviderMetadata {

    /**
     * Returns the provider type this metadata implements.
     */
    AiProviderType getProviderType();

    /**
     * Returns the default API URL for this provider.
     */
    String getDefaultApiUrl();

    /**
     * Returns a list of suggested/recommended models for this provider.
     * May be empty for providers like Ollama where models are user-configured.
     */
    List<String> getSuggestedModels();

    /**
     * Returns the model flavors (per-model request presets) this provider
     * offers. Flavors are selectable per AI integration in the admin UI and
     * are applied by {@link #createClient} from the persisted flavor id.
     *
     * <p>Defaults to an empty list, which hides the flavor field for this
     * provider in the form. Providers that offer flavors must always include
     * a {@code "standard"} entry.
     */
    default List<ModelFlavor> getFlavors() {
        return List.of();
    }

    /**
     * Returns whether this provider requires an API key.
     */
    boolean requiresApiKey();

    /**
     * Whether this provider is deprecated: existing integrations keep resolving and running, but
     * the admin form no longer offers it for new integrations or other providers' integrations.
     */
    default boolean isDeprecated() {
        return false;
    }

    /**
     * Derives settings the form does not set directly, such as an API URL implied
     * by another setting. Makes no network calls, so it can run on unsaved values.
     * Callers run it before {@link #validateConfiguration} and before building a client.
     */
    default void canonicalize(AiIntegration integration) {
    }

    /**
     * Validates provider-specific settings and the resolved plaintext key before
     * saving, after {@link #canonicalize} has run.
     * A null key denotes an explicitly cleared or not yet configured credential.
     */
    default void validateConfiguration(AiIntegration integration, String apiKey) {
    }

    /** Whether changing settings requires rechecking a retained key against the provider. */
    default boolean requiresRetainedKeyValidation(AiIntegration previous, AiIntegration updated) {
        return false;
    }

    /**
     * Builds a configured RestClient for this provider.
     *
     * @param integration the AI integration configuration
     * @param decryptedApiKey the decrypted API key (may be null for providers that don't require it)
     * @return configured RestClient
     */
    RestClient buildRestClient(AiIntegration integration, String decryptedApiKey);

    /**
     * Creates an AiClient instance for this provider.
     *
     * @param restClient the configured RestClient
     * @param integration the AI integration configuration
     * @return configured AiClient
     */
    AiClient createClient(RestClient restClient, AiIntegration integration);
}
