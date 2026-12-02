package org.remus.giteabot.ai.openrouter;

import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.AiProviderMetadata;
import org.remus.giteabot.ai.model.AiProviderType;
import org.remus.giteabot.config.ApplicationName;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

import java.util.List;

/** First-class OpenRouter configuration and credential validation. */
@Component
public class OpenRouterProviderMetadata implements AiProviderMetadata {
    // Popular model suggestions checked at https://openrouter.ai/models?order=most-popular on 2026-10-05.
    public static final List<String> SUGGESTED_MODELS = List.of(
            "openrouter/auto",
            "tencent/hy4-flash",
            "deepseek/deepseek-v4.1-flash-1017",
            "z-ai/glm-5.3-flash"
    );
    private final RestClient.Builder restClientBuilder;
    private final ApplicationName applicationName;

    /** Retains configured timeouts/TLS settings, but never redirects a credential to another host. */
    public OpenRouterProviderMetadata(ObjectProvider<RestClient.Builder> builders,
                                      ClientHttpRequestFactoryBuilder<?> requestFactoryBuilder,
                                      HttpClientSettings settings, ApplicationName applicationName) {
        this.restClientBuilder = builders.getObject().requestFactory(requestFactoryBuilder
                .build(settings.withRedirects(HttpRedirects.DONT_FOLLOW)));
        this.applicationName = applicationName;
    }

    @Override public AiProviderType getProviderType() { return AiProviderType.OPENROUTER; }
    @Override public String getDefaultApiUrl() { return OpenRouterRegion.GLOBAL.getApiRoot(); }
    @Override public List<String> getSuggestedModels() { return SUGGESTED_MODELS; }
    @Override public boolean requiresApiKey() { return true; }

    @Override
    public boolean requiresRetainedKeyValidation(AiIntegration previous, AiIntegration updated) {
        return previous.getOpenRouterRegion() != updated.getOpenRouterRegion();
    }

    @Override
    public void canonicalize(AiIntegration integration) {
        if (integration.getOpenRouterRegion() != null) {
            integration.setApiUrl(integration.getOpenRouterRegion().getApiRoot());
        }
    }

    @Override
    public void validateConfiguration(AiIntegration integration, String apiKey) {
        validateSettings(integration);
        if (apiKey == null || apiKey.isBlank()) {
            if (integration.getId() == null || integration.getApiKey() == null || integration.getApiKey().isBlank()) {
                throw new IllegalArgumentException("OpenRouter requires an inference API key");
            }
            // A retained ciphertext was already verified on entry; model edits need no network request.
            return;
        }
        JsonNode response;
        try {
            response = buildRestClient(integration, apiKey).get().uri("/v1/key").retrieve().body(JsonNode.class);
        } catch (RestClientResponseException e) {
            // Provider error bodies may contain credential/account details. Do not expose them in flash messages or logs.
            throw new IllegalArgumentException("OpenRouter key verification failed (HTTP " + e.getStatusCode().value() + ")");
        } catch (RestClientException e) {
            throw new IllegalArgumentException("OpenRouter key verification is unavailable");
        }
        // Key-type flags fail closed; the fixed global route tolerates omitted regional restrictions.
        // https://openrouter.ai/docs/api/api-reference/api-keys/get-current-api-key
        JsonNode data = response == null ? null : response.get("data");
        if (data == null || !data.path("is_management_key").isBoolean() || data.path("is_management_key").asBoolean()
                || !data.path("is_provisioning_key").isBoolean() || data.path("is_provisioning_key").asBoolean()) {
            throw new IllegalArgumentException("OpenRouter key is not a verified inference key");
        }
        JsonNode allowedRegions = data.get("allowed_data_regions");
        if (allowedRegions == null && integration.getOpenRouterRegion() == OpenRouterRegion.GLOBAL) {
            return;
        }
        boolean allowed = false;
        if (allowedRegions != null && allowedRegions.isArray()) {
            for (JsonNode region : allowedRegions) {
                allowed |= region.isString() && region.asString().equals(integration.getOpenRouterRegion().getDataRegion());
            }
        }
        if (!allowed) {
            throw new IllegalArgumentException("The OpenRouter key/account does not allow the selected region");
        }
    }

    @Override
    public RestClient buildRestClient(AiIntegration integration, String decryptedApiKey) {
        validateSettings(integration);
        if (decryptedApiKey == null || decryptedApiKey.isBlank()) {
            throw new IllegalArgumentException("OpenRouter requires an inference API key");
        }
        return restClientBuilder.clone()
                .baseUrl(integration.getOpenRouterRegion().getApiRoot())
                .defaultHeader("Authorization", "Bearer " + decryptedApiKey)
                .defaultHeader("Content-Type", "application/json")
                .defaultStatusHandler(HttpStatusCode::is3xxRedirection, (request, response) -> {
                    throw new RestClientException("OpenRouter redirects are not allowed");
                })
                .build();
    }

    @Override
    public AiClient createClient(RestClient restClient, AiIntegration integration) {
        validateSettings(integration);
        return new OpenRouterClient(restClient, integration.getModel(), integration.getMaxTokens(),
                !integration.isUseLegacyToolCalling(), new OpenRouterRequest.ProviderPreferences(true, false,
                integration.getOpenRouterDataCollection().getWireValue(), integration.isOpenRouterZdr()),
                applicationName.get());
    }

    private void validateSettings(AiIntegration integration) {
        if (integration.getOpenRouterRegion() == null || integration.getOpenRouterDataCollection() == null) {
            throw new IllegalArgumentException("Select a valid OpenRouter region and data-collection policy");
        }
        if (integration.getModel() == null || integration.getModel().isBlank()
                || integration.getMaxTokens() <= 0 || integration.getContextWindowTokens() <= 0) {
            throw new IllegalArgumentException("OpenRouter requires a model ID and positive token limits");
        }
        String flavor = integration.getModelFlavor();
        if (flavor != null && !flavor.isBlank() && !"standard".equals(flavor)) {
            throw new IllegalArgumentException("OpenRouter currently supports the provider-default model flavor");
        }
    }
}
