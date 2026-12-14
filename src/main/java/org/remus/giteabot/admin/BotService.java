package org.remus.giteabot.admin;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.systemsettings.BotToolConfigurationRepository;
import org.remus.giteabot.util.CopyNames;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class BotService {

    private final BotRepository botRepository;
    private final BotToolConfigurationRepository botToolConfigurationRepository;
    private final EncryptionService encryptionService;
    private final GitIntegrationRepository gitIntegrationRepository;
    private final EntityManager entityManager;

    @Transactional(readOnly = true)
    public List<Bot> findAll() {
        return botRepository.findAllWithIntegrations();
    }

    @Transactional(readOnly = true)
    public Optional<Bot> findById(Long id) {
        return botRepository.findByIdWithIntegrations(id);
    }

    @Transactional(readOnly = true)
    public Optional<Bot> findByWebhookSecret(String secret) {
        return botRepository.findByWebhookSecret(secret);
    }

    public Bot save(Bot bot) {
        return save(bot, false);
    }

    /**
     * Saves a bot, resolving the webhook signing secret from the form input.
     *
     * <p>The secret field is a one-way write: the stored value is never echoed
     * back into the form. A blank field therefore means "keep the stored
     * value", while {@code clearSigningSecret} requests explicit removal (the
     * Clear button in the UI).</p>
     */
    public Bot save(Bot bot, boolean clearSigningSecret) {
        // Blank means "not set"; an unknown code is refused rather than silently ignored.
        String language = bot.getLanguage();
        if (language != null && !language.isBlank() && !BotLanguages.isSupported(language)) {
            throw new IllegalArgumentException("Unsupported bot language: " + language);
        }
        bot.setLanguage(BotLanguages.normalize(language));
        if (bot.getGitIntegration() != null) {
            GitIntegration integration = gitIntegrationRepository.findByIdForUpdate(bot.getGitIntegration().getId())
                    .orElseThrow(() -> new IllegalArgumentException("Git Integration not found"));
            entityManager.refresh(integration, LockModeType.PESSIMISTIC_WRITE);
            if (integration.isDeletionPending()) {
                throw new IllegalStateException("Git Integration deletion is pending");
            }
            bot.setGitIntegration(integration);
        }
        if (bot.getWebhookSecret() == null) {
            bot.setWebhookSecret(UUID.randomUUID().toString());
        }
        // Encrypt a newly provided webhook signing secret; keep the stored one
        // when the form field is left blank on update (same pattern as the
        // git integration token). The explicit Clear button overrides keeping.
        String signingSecret = bot.getWebhookSigningSecret();
        if (signingSecret != null && !signingSecret.isBlank()) {
            bot.setWebhookSigningSecret(encryptionService.encrypt(signingSecret));
        } else if (clearSigningSecret) {
            bot.setWebhookSigningSecret(null);
        } else if (bot.getId() != null) {
            botRepository.findById(bot.getId())
                    .ifPresent(existing -> bot.setWebhookSigningSecret(existing.getWebhookSigningSecret()));
        } else {
            bot.setWebhookSigningSecret(null);
        }
        if (bot.getToolConfiguration() == null) {
            // Defensive fallback for callers that bypass the BotController
            // (integration tests, scripts): assign the Default tool
            // configuration so the mandatory FK is always satisfied. The
            // Default row and its initial built-in tool selections are
            // created by Flyway migration V12.
            botToolConfigurationRepository.findByDefaultEntryTrue()
                    .ifPresent(bot::setToolConfiguration);
        }
        if (bot.getToolConfiguration() == null) {
            // Fail fast with a clear domain error rather than letting the
            // NOT NULL / FK constraint surface as an opaque
            // DataIntegrityViolationException at flush time.
            throw new IllegalStateException(
                    "No tool configuration assigned and no default tool configuration exists. "
                            + "Ensure Flyway migration V12 has run, or assign a BotToolConfiguration "
                            + "explicitly before saving the bot.");
        }
        return botRepository.save(bot);
    }

    /**
     * Returns the bot's decrypted webhook signing secret, or {@code null} when
     * none is configured (signature verification then stays disabled).
     */
    @Transactional(readOnly = true)
    public String getDecryptedWebhookSigningSecret(Bot bot) {
        String secret = bot.getWebhookSigningSecret();
        if (secret == null || secret.isBlank()) {
            return null;
        }
        return encryptionService.decrypt(secret);
    }

    /**
     * Persists a {@link Bot#copy() copy} of the given bot under a free {@code "Copy of …"} name,
     * so a variant (for example the same setup against another AI integration) can be created
     * without retyping the form. {@link #save(Bot)} gives the copy its own webhook secret.
     *
     * @throws IllegalArgumentException if no bot has the given id
     */
    public Bot cloneBot(Long sourceId) {
        Bot source = botRepository.findByIdWithIntegrations(sourceId)
                .orElseThrow(() -> new IllegalArgumentException("Bot not found"));
        Bot clone = source.copy();
        clone.setName(CopyNames.unique(source.getName(), botRepository::existsByName));
        return save(clone);
    }

    public void deleteById(Long id) {
        botRepository.deleteById(id);
    }

    public void incrementWebhookCallCount(Bot bot) {
        // Never merge an old webhook snapshot: it may restore a fenced integration assignment.
        if (entityManager.contains(bot)) {
            entityManager.detach(bot);
        }
        Instant now = Instant.now();
        if (!requireSingleRowUpdated("webhook call count", bot.getId(),
                botRepository.incrementWebhookCallCount(bot.getId(), now))) {
            return;
        }
        bot.setWebhookCallCount(bot.getWebhookCallCount() + 1);
        bot.setLastWebhookAt(now);
    }

    public void recordError(Bot bot, String errorMessage) {
        if (entityManager.contains(bot)) {
            entityManager.detach(bot);
        }
        Instant now = Instant.now();
        if (!requireSingleRowUpdated("last error", bot.getId(),
                botRepository.recordError(bot.getId(), errorMessage, now))) {
            return;
        }
        bot.setLastErrorMessage(errorMessage);
        bot.setLastErrorAt(now);
    }

    /**
     * Surfaces audit updates that matched no row instead of dropping them
     * silently. A zero-row result means the persisted bot vanished (or was
     * replaced) after the caller loaded the stale snapshot the webhook still
     * holds. Returns {@code false} without touching the in-memory snapshot so
     * unpersisted state can never be mistaken for recorded state.
     */
    private boolean requireSingleRowUpdated(String field, Long botId, int updatedRows) {
        if (updatedRows != 1) {
            log.error("Bot {} {} update matched {} rows; the persisted bot may have been deleted "
                    + "or replaced, so the webhook state was not recorded", botId, field, updatedRows);
            return false;
        }
        return true;
    }

    /**
     * Parses the bot's {@link Bot#getUserWhitelist() user-whitelist} blob
     * into a case-insensitive lookup set of trimmed, lower-cased
     * usernames. Accepts both newline and comma separators (mixed
     * allowed) so operators can enter the list in whichever style they
     * prefer in the admin UI.
     *
     * <p>Returns an empty set when the whitelist is {@code null} or
     * blank — callers that treat an empty set as "everyone allowed"
     * preserve the unrestricted historical behaviour. The bot entity
     * intentionally holds no logic for this (JPA entities stay anaemic);
     * all whitelist semantics live here in the service layer.</p>
     */
    @Transactional(readOnly = true)
    public Set<String> getAllowedUsernames(Bot bot) {
        if (bot == null) {
            return Set.of();
        }
        String raw = bot.getUserWhitelist();
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String token : raw.split("[,\\r\\n]+")) {
            String trimmed = token.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed.toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    /**
     * Membership check against an already-computed allowed-username set.
     * Extracted so {@link BotWebhookService#isCallerAllowed} can reuse
     * the set it already holds without calling {@link #getAllowedUsernames}
     * a second time.
     *
     * <p>Empty {@code allowed} ⇒ everyone is permitted (unrestricted).
     * {@code null} / blank {@code username} ⇒ blocked when a whitelist
     * is configured.</p>
     */
    public boolean isUsernameInSet(Set<String> allowed, String username) {
        if (allowed.isEmpty()) {
            return true;
        }
        if (username == null || username.isBlank()) {
            return false;
        }
        return allowed.contains(username.trim().toLowerCase(Locale.ROOT));
    }
}
