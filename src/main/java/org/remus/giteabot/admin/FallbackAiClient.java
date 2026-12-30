package org.remus.giteabot.admin;

import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.ai.AiAuditContext;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.model.AiMessage;
import org.remus.giteabot.ai.model.ChatTurn;
import org.remus.giteabot.ai.model.ToolDescriptor;
import org.springframework.web.client.HttpClientErrorException;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.LongFunction;

/**
 * Client of an AI integration with a fallback integration (#767). A call the primary's provider
 * refuses for exhausted credit ({@link AiClient#isCreditExhaustedError}) is repeated once with the
 * fallback's client, and the primary is skipped for the cool-down ({@link AiCreditCooldown}), after
 * which it is tried again. Every other failure is rethrown unchanged.
 *
 * <p>Both clients are fully decorated integration clients ({@link AiClientFactory#getClient}), so
 * each records its attempts under its own integration name and prices; the repeated call keeps the
 * audit round of the refused one. The fallback is looked up on each use, so editing or deleting it
 * takes effect without rebuilding this client. A fallback can have a fallback of its own; an
 * integration already tried in the current call is never tried again, so a chain ends after each
 * integration had its turn, with the last refusal rethrown.</p>
 */
@Slf4j
final class FallbackAiClient implements AiClient {

    /** A resolved fallback integration: its name for the log, its decorated client. */
    record Target(String name, AiClient client) {}

    /** Integrations already tried in the call running on this thread. */
    private static final ThreadLocal<Set<Long>> TRIED = new ThreadLocal<>();

    private final AiClient primary;
    private final long primaryId;
    private final long primaryVersion;
    private final String primaryName;
    private final long fallbackId;
    private final LongFunction<Optional<Target>> resolver;
    private final AiCreditCooldown cooldown;
    /** The fallback client used last, so error classification also knows its provider. */
    private volatile AiClient lastFallback;

    FallbackAiClient(AiClient primary, long primaryId, long primaryVersion, String primaryName,
                     long fallbackId, LongFunction<Optional<Target>> resolver, AiCreditCooldown cooldown) {
        this.primary = primary;
        this.primaryId = primaryId;
        this.primaryVersion = primaryVersion;
        this.primaryName = primaryName;
        this.fallbackId = fallbackId;
        this.resolver = resolver;
        this.cooldown = cooldown;
    }

    @Override
    public ChatTurn chat(List<AiMessage> conversationHistory, String newUserMessage,
                         List<ToolDescriptor> tools, String systemPrompt, Integer maxTokensOverride) {
        return withTriedIntegrations(tried -> chat(tried, conversationHistory, newUserMessage, tools,
                systemPrompt, maxTokensOverride));
    }

    private ChatTurn chat(Set<Long> tried, List<AiMessage> conversationHistory, String newUserMessage,
                          List<ToolDescriptor> tools, String systemPrompt, Integer maxTokensOverride) {
        if (cooldown.isCoolingDown(primaryId, primaryVersion)) {
            Optional<Target> target = usableFallback(tried);
            if (target.isPresent()) {
                return target.get().client().chat(conversationHistory, newUserMessage, tools,
                        systemPrompt, maxTokensOverride);
            }
        }
        try {
            return primary.chat(conversationHistory, newUserMessage, tools, systemPrompt, maxTokensOverride);
        } catch (RuntimeException e) {
            if (!primary.isCreditExhaustedError(e)) {
                throw e;
            }
            cooldown.markExhausted(primaryId, primaryVersion);
            Optional<Target> target = usableFallback(tried);
            if (target.isEmpty()) {
                throw e;
            }
            log.warn("AI integration '{}' has no credit left, repeating the call with fallback integration '{}';"
                            + " '{}' is tried again in {}: {}",
                    primaryName, target.get().name(), primaryName, cooldown.cooldown(), e.getMessage());
            // The repeated call is the same logical call: it keeps the audit round.
            AiAuditContext.markRetry();
            return target.get().client().chat(conversationHistory, newUserMessage, tools,
                    systemPrompt, maxTokensOverride);
        }
    }

    /** The window of the integration at the end of the fallback chain that serves the calls now. */
    @Override
    public int contextWindowTokens() {
        return withTriedIntegrations(tried -> {
            Optional<Target> target = cooldown.isCoolingDown(primaryId, primaryVersion)
                    ? usableFallback(tried) : Optional.empty();
            return target.map(Target::client).orElse(primary).contextWindowTokens();
        });
    }

    /** Runs {@code action} with the integrations already tried on this thread, including this one. */
    private <T> T withTriedIntegrations(Function<Set<Long>, T> action) {
        Set<Long> tried = TRIED.get();
        boolean outermost = tried == null;
        if (outermost) {
            tried = new HashSet<>();
            TRIED.set(tried);
        }
        try {
            tried.add(primaryId);
            return action.apply(tried);
        } finally {
            if (outermost) {
                TRIED.remove();
            }
        }
    }

    /**
     * The fallback, unless it was already tried in this call, no longer exists, or speaks another
     * tool-calling mode than the primary (saving refuses that, the check guards stale rows).
     */
    private Optional<Target> usableFallback(Set<Long> tried) {
        if (tried.contains(fallbackId)) {
            return Optional.empty();
        }
        Optional<Target> target = resolver.apply(fallbackId);
        if (target.isEmpty()) {
            return target;
        }
        if (target.get().client().supportsNativeTools() != primary.supportsNativeTools()) {
            log.warn("Fallback integration '{}' of '{}' uses another tool-calling mode; not switching",
                    target.get().name(), primaryName);
            return Optional.empty();
        }
        lastFallback = target.get().client();
        return target;
    }

    @Override
    public boolean supportsNativeTools() {
        return primary.supportsNativeTools();
    }

    @Override
    public boolean isPromptTooLongError(HttpClientErrorException e) {
        AiClient fallback = lastFallback;
        return primary.isPromptTooLongError(e) || fallback != null && fallback.isPromptTooLongError(e);
    }

    @Override
    public boolean isProviderUnavailableError(Throwable error) {
        AiClient fallback = lastFallback;
        return primary.isProviderUnavailableError(error)
                || fallback != null && fallback.isProviderUnavailableError(error);
    }

    @Override
    public boolean isCreditExhaustedError(Throwable error) {
        AiClient fallback = lastFallback;
        return primary.isCreditExhaustedError(error)
                || fallback != null && fallback.isCreditExhaustedError(error);
    }
}
