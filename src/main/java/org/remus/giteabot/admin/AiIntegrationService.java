package org.remus.giteabot.admin;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.ai.AiProviderMetadata;
import org.remus.giteabot.ai.AiProviderRegistry;
import org.remus.giteabot.util.CopyNames;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class AiIntegrationService {

    private final AiIntegrationRepository aiIntegrationRepository;
    private final EncryptionService encryptionService;
    private final AiProviderRegistry providerRegistry;
    private final AiIntegrationConcurrencyLimiter concurrencyLimiter;
    private final AiCreditCooldown creditCooldown;

    @Transactional(readOnly = true)
    public List<AiIntegration> findAll() {
        return aiIntegrationRepository.findAll();
    }

    @Transactional(readOnly = true)
    public Optional<AiIntegration> findById(Long id) {
        return aiIntegrationRepository.findById(id);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AiIntegration save(AiIntegration integration) {
        return save(integration, false);
    }

    /**
     * Saves an AI integration, resolving the API key from the form input.
     *
     * <p>The key field is a one-way write: the stored value is never echoed
     * back into the form. A blank field therefore means "keep the stored
     * value" for the same provider, while {@code clearApiKey} requests explicit removal (the Clear
     * button in the UI). Re-encrypting the kept ciphertext would corrupt the
     * key, so only freshly provided plaintext keys are encrypted.</p>
     */
    // Repository methods own their transactions; provider HTTP validation must not hold a database connection.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AiIntegration save(AiIntegration integration, boolean clearApiKey) {
        String apiKey = integration.getApiKey();
        boolean newKey = apiKey != null && !apiKey.isBlank();
        String validationKey = newKey ? apiKey : null;
        AiProviderMetadata provider = providerRegistry.getProviderOrThrow(integration.getProviderType());
        AiIntegration existing = newKey ? null : findRetainedKeyOwner(integration, clearApiKey).orElse(null);
        String retainedCiphertext = existing != null ? existing.getApiKey() : null;
        if (existing != null && provider.requiresRetainedKeyValidation(existing, integration)) {
            validationKey = decryptApiKey(existing);
            if (validationKey == null || validationKey.isBlank()) {
                throw new IllegalArgumentException("Enter an API key to change provider settings");
            }
        }
        // Keep ciphertext available to provider validation without decrypting it on an ordinary edit.
        integration.setApiKey(newKey ? apiKey : retainedCiphertext);
        provider.canonicalize(integration);
        provider.validateConfiguration(integration, validationKey);
        validateFallback(integration);
        integration.setApiKey(newKey ? encryptionService.encrypt(apiKey) : retainedCiphertext);
        AiIntegration saved = aiIntegrationRepository.save(integration);
        // A save is the operator's signal that the integration is usable again (a new key, a top-up);
        // it ends the cool-down even when no column changed and no UPDATE was issued.
        if (saved.getId() != null) {
            creditCooldown.clear(saved.getId());
        }
        return saved;
    }

    /**
     * The stored integration whose key a blank key field keeps: empty for a new
     * integration or when {@code clearApiKey} asks to remove the key. Callers
     * handle a newly entered key themselves.
     *
     * @throws IllegalArgumentException if the integration no longer exists
     * @throws ProviderChangedException if the provider changed while a key is stored, because a key
     *                                  never carries over to another provider
     */
    public Optional<AiIntegration> findRetainedKeyOwner(AiIntegration integration, boolean clearApiKey) {
        if (clearApiKey || integration.getId() == null) {
            return Optional.empty();
        }
        AiIntegration existing = findById(integration.getId())
                .orElseThrow(() -> new IllegalArgumentException("AI integration not found"));
        // Only a stored key is at stake: an integration without one (Ollama, llama.cpp, a keyless
        // OpenAI-compatible server) can change provider with nothing to clear.
        boolean existingHasKey = existing.getApiKey() != null && !existing.getApiKey().isBlank();
        if (existingHasKey && !Objects.equals(existing.getProviderType(), integration.getProviderType())) {
            throw new ProviderChangedException();
        }
        return Optional.of(existing);
    }

    /**
     * Checks the fallback settings around {@code integration} before it is saved: its fallback must
     * exist, must not lead back to it (directly or through a chain), and must use the same
     * tool-calling mode — a switch can happen in the middle of an agent conversation, whose history
     * only one mode can continue. The same mode rule applies to every integration that already uses
     * {@code integration} as its fallback, so changing the mode here cannot break them.
     * Replaces the referenced fallback with the stored row.
     *
     * @throws IllegalArgumentException if a rule is broken
     */
    void validateFallback(AiIntegration integration) {
        AiIntegration reference = integration.getFallbackIntegration();
        if (reference != null) {
            AiIntegration fallback = reference.getId() == null ? null
                    : aiIntegrationRepository.findById(reference.getId()).orElse(null);
            if (fallback == null) {
                throw new IllegalArgumentException("The fallback AI integration no longer exists");
            }
            Set<Long> chain = new HashSet<>();
            if (integration.getId() != null) {
                chain.add(integration.getId());
            }
            for (AiIntegration step = fallback; step != null; step = step.getFallbackIntegration()) {
                if (!chain.add(step.getId())) {
                    throw new IllegalArgumentException("The fallback integration '" + fallback.getName()
                            + "' leads back to this integration; a fallback chain must not form a cycle");
                }
            }
            if (fallback.usesNativeToolCalling() != integration.usesNativeToolCalling()) {
                throw new IllegalArgumentException("The fallback integration '" + fallback.getName()
                        + "' must use the same tool-calling mode (native or legacy) as this integration");
            }
            integration.setFallbackIntegration(fallback);
        }
        if (integration.getId() != null) {
            for (AiIntegration user : aiIntegrationRepository.findByFallbackIntegrationId(integration.getId())) {
                if (user.usesNativeToolCalling() != integration.usesNativeToolCalling()) {
                    throw new IllegalArgumentException("The integration '" + user.getName()
                            + "' uses this one as its fallback and must keep the same tool-calling mode"
                            + " (native or legacy)");
                }
            }
        }
    }

    /** A blank key field cannot keep the stored key once the provider changed. */
    public static final class ProviderChangedException extends IllegalArgumentException {
        ProviderChangedException() {
            super("Enter a new API key or explicitly clear the stored key when changing providers");
        }
    }

    public void deleteById(Long id) {
        aiIntegrationRepository.deleteById(id);
        concurrencyLimiter.forget(id);
    }

    /**
     * Persists an {@link AiIntegration#copy() exact copy} of the given integration, stored API
     * key included, under a free {@code "Copy of …"} name, so a variant (for example the same
     * account with a different model) can be created without retyping the form. The caller opens
     * the saved copy in edit mode, where a blank key field keeps the copied key.
     *
     * @throws IllegalArgumentException if no integration has the given id
     */
    public AiIntegration cloneIntegration(Long sourceId) {
        AiIntegration source = aiIntegrationRepository.findById(sourceId)
                .orElseThrow(() -> new IllegalArgumentException("AI integration not found"));
        AiIntegration clone = source.copy();
        clone.setName(CopyNames.unique(source.getName(), aiIntegrationRepository::existsByName));
        return aiIntegrationRepository.save(clone);
    }

    public String decryptApiKey(AiIntegration integration) {
        String apiKey = integration.getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            return null;
        }
        return encryptionService.decrypt(apiKey);
    }
}
