package org.remus.giteabot.admin;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.ai.AbstractAiClient;
import org.remus.giteabot.ai.AiAuditRecorder;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.AiProviderMetadata;
import org.remus.giteabot.ai.AiProviderRegistry;
import org.remus.giteabot.ai.LanguageInstructionAiClient;
import org.remus.giteabot.ai.ProviderRetryNotifier;
import org.remus.giteabot.ai.RetryAiClient;
import org.remus.giteabot.ai.model.StopReason;
import org.remus.giteabot.ai.model.TokenPrices;
import org.remus.giteabot.aiusage.AiUsageService;
import org.remus.giteabot.config.AiRetryProperties;
import org.remus.giteabot.config.AiUsageProperties;
import org.remus.giteabot.config.BotLanguages;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Factory that creates and caches {@link AiClient} instances from persisted
 * {@link AiIntegration} entities.  Clients are cached by integration ID and
 * {@link AiIntegration#getUpdatedAt()} so that a configuration change in the
 * database automatically triggers a new client to be built.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiClientFactory {

    private final AiIntegrationService aiIntegrationService;
    private final AiProviderRegistry providerRegistry;
    private final AiUsageService aiUsageService;
    private final AiUsageProperties usageProperties;
    private final AiRetryProperties retryProperties;
    private final ProviderRetryNotifier retryNotifier;
    private final AiCreditCooldown creditCooldown;

    /** Cache key = integrationId, value = (updatedAt-millis, client). */
    private final ConcurrentMap<Long, CachedClient> cache = new ConcurrentHashMap<>();

    /**
     * Returns an {@link AiClient} configured according to the given integration.
     * Results are cached and re-created when the integration's updatedAt changes.
     */
    public AiClient getClient(AiIntegration integration) {
        CachedClient cached = cache.get(integration.getId());
        long updatedMillis = integration.getUpdatedAt().toEpochMilli();
        if (cached != null && cached.updatedAtMillis == updatedMillis) {
            return cached.client;
        }

        AiClient client = buildClient(integration);
        cache.put(integration.getId(), new CachedClient(updatedMillis, client));
        log.info("Built new AiClient for integration '{}' (provider={})",
                integration.getName(), integration.getProviderType());
        return client;
    }

    /**
     * The client a bot's agents and workflows use: {@code client} (the bot's integration client)
     * with the bot's response-language instruction appended to every system prompt (#680). A bot
     * without a language gets {@code client} itself, so its prompts are unchanged.
     */
    public static AiClient inBotLanguage(AiClient client, Bot bot) {
        String instruction = bot == null ? null : BotLanguages.promptInstruction(bot.getLanguage());
        if (client == null || instruction == null) {
            return client;
        }
        return new LanguageInstructionAiClient(client, instruction);
    }

    /**
     * The provider's own client for a plaintext key, without the retry and
     * audit wrappers {@link #getClient} adds and without caching.
     */
    public AiClient createUnwrappedClient(AiProviderMetadata provider, AiIntegration integration, String apiKey) {
        AiClient client = provider.createClient(provider.buildRestClient(integration, apiKey), integration);
        if (client instanceof AbstractAiClient abstractClient) {
            abstractClient.setContextWindowTokens(integration.getContextWindowTokens());
        }
        return client;
    }

    private AiClient buildClient(AiIntegration integration) {
        AiProviderMetadata provider = providerRegistry.getProviderOrThrow(integration.getProviderType());
        // A key can be optional (OpenAI-compatible local servers): use it whenever one is stored.
        boolean hasStoredKey = integration.getApiKey() != null && !integration.getApiKey().isBlank();
        String decryptedApiKey = provider.requiresApiKey() || hasStoredKey
                ? aiIntegrationService.decryptApiKey(integration) : null;
        AiClient client = createUnwrappedClient(provider, integration, decryptedApiKey);
        AiClient decorated = decorate(client, integration.getName(), TokenPrices.ofNullable(
                integration.getPriceInputPerMtok(), integration.getPriceOutputPerMtok(),
                integration.getPriceCacheWritePerMtok(), integration.getPriceCacheReadPerMtok()));
        AiIntegration fallback = integration.getFallbackIntegration();
        if (fallback == null || fallback.getId() == null) {
            return decorated;
        }
        // Changing the fallback setting saves this integration, which rebuilds this client.
        return new FallbackAiClient(decorated, integration.getId(), integration.getUpdatedAt().toEpochMilli(),
                integration.getName(), fallback.getId(), this::resolveFallback, creditCooldown);
    }

    /** The current row and client of a fallback integration; empty once it was deleted. */
    private Optional<FallbackAiClient.Target> resolveFallback(long id) {
        return aiIntegrationService.findById(id)
                .map(integration -> new FallbackAiClient.Target(integration.getName(), getClient(integration)));
    }

    /**
     * Wraps a provider client the way {@link #getClient} does: provider retries, and audit
     * recording of every logical call (round) and every request to the provider (attempt),
     * tagged with {@code integrationName}.
     */
    public AiClient decorate(AiClient client, String integrationName) {
        return decorate(client, integrationName, null);
    }

    /**
     * As {@link #decorate(AiClient, String)}, pricing every recorded attempt with {@code prices}
     * ({@code null}: unpriced). The cached client is rebuilt when the integration changes, so the
     * prices are those in effect when the usage is recorded.
     */
    public AiClient decorate(AiClient client, String integrationName, TokenPrices prices) {
        AiAuditRecorder recorder = new IntegrationAuditRecorder(integrationName, prices, aiUsageService);
        if (client instanceof AbstractAiClient abstractClient) {
            abstractClient.setAuditRecorder(recorder);
            abstractClient.setUsageProperties(usageProperties);
        }
        return new RetryAiClient(client, retryProperties, retryNotifier, recorder);
    }

    /**
     * Bridges client-side audit callbacks to the {@link AiUsageService}, tagging every record
     * with the integration name. The service attaches it to the current workflow run from the
     * {@link org.remus.giteabot.ai.AiAuditContext} thread-local.
     */
    private record IntegrationAuditRecorder(String integrationName, TokenPrices prices,
                                            AiUsageService aiUsageService) implements AiAuditRecorder {

        @Override
        public void attemptStarted() {
            aiUsageService.attemptStarted(integrationName, prices);
        }

        @Override
        public void recordUsage(long inputTokens, long outputTokens,
                                long cacheCreationInputTokens, long cacheReadInputTokens,
                                String rawRequest, String rawResponse) {
            aiUsageService.usageReported(inputTokens, outputTokens,
                    cacheCreationInputTokens, cacheReadInputTokens, rawRequest, rawResponse);
        }

        @Override
        public void attemptSucceeded(StopReason stopReason) {
            aiUsageService.attemptSucceeded(stopReason);
        }

        @Override
        public void attemptFailed(Throwable error) {
            aiUsageService.attemptFailed(error);
        }

    }

    private record CachedClient(long updatedAtMillis, AiClient client) {}
}
