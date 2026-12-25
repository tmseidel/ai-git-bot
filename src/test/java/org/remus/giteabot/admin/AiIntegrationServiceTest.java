package org.remus.giteabot.admin;

import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.ai.model.AiProviderType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.ai.AiProviderMetadata;
import org.remus.giteabot.ai.AiProviderRegistry;
import org.remus.giteabot.ai.ollama.OllamaProviderMetadata;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AiIntegrationServiceTest {

    @Mock
    private AiIntegrationRepository aiIntegrationRepository;

    @Mock
    private EncryptionService encryptionService;

    @Mock private AiProviderRegistry providerRegistry;
    @Mock private AiProviderMetadata provider;
    @Mock
    private AiIntegrationConcurrencyLimiter concurrencyLimiter;

    @Mock
    private AiCreditCooldown creditCooldown;

    @InjectMocks
    private AiIntegrationService aiIntegrationService;

    @BeforeEach
    void providers() {
        lenient().when(providerRegistry.getProviderOrThrow(any())).thenReturn(provider);
    }

    @Test
    void save_encryptsApiKey() {
        AiIntegration integration = new AiIntegration();
        integration.setApiKey("plain-api-key");
        when(encryptionService.encrypt("plain-api-key")).thenReturn("encrypted-value");
        when(aiIntegrationRepository.save(any(AiIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AiIntegration result = aiIntegrationService.save(integration);

        assertEquals("encrypted-value", result.getApiKey());
        verify(encryptionService).encrypt("plain-api-key");
    }

    @Test
    void save_alwaysCallsEncrypt() {
        AiIntegration integration = new AiIntegration();
        integration.setApiKey("any-api-key");
        when(encryptionService.encrypt("any-api-key")).thenReturn("encrypted-value");
        when(aiIntegrationRepository.save(any(AiIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AiIntegration result = aiIntegrationService.save(integration);

        assertEquals("encrypted-value", result.getApiKey());
        verify(encryptionService).encrypt("any-api-key");
    }

    @Test
    void save_blankApiKeyOnUpdate_keepsStoredKeyWithoutReEncrypting() {
        AiIntegration integration = new AiIntegration();
        integration.setId(7L);
        integration.setApiKey("");
        AiIntegration existing = new AiIntegration();
        existing.setApiKey("stored-encrypted-key");
        when(aiIntegrationRepository.findById(7L)).thenReturn(Optional.of(existing));
        when(aiIntegrationRepository.save(any(AiIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AiIntegration result = aiIntegrationService.save(integration);

        assertEquals("stored-encrypted-key", result.getApiKey());
        verifyNoInteractions(encryptionService);
        verify(provider).validateConfiguration(integration, null);
    }

    @Test
    void save_providerChangeCannotReuseAStoredKey() {
        AiIntegration existing = new AiIntegration();
        existing.setProviderType(AiProviderType.OPENAI);
        existing.setApiKey("stored-encrypted-key");
        when(aiIntegrationRepository.findById(7L)).thenReturn(Optional.of(existing));
        AiIntegration changed = new AiIntegration();
        changed.setId(7L);
        changed.setProviderType(AiProviderType.OPENROUTER);

        assertThrows(IllegalArgumentException.class, () -> aiIntegrationService.save(changed));

        verifyNoInteractions(encryptionService);
        verify(aiIntegrationRepository, never()).save(any());
    }

    @Test
    void save_switchToKeylessOllamaStillRequiresExplicitClear() {
        AiIntegration existing = new AiIntegration();
        existing.setProviderType(AiProviderType.OPENAI);
        existing.setApiKey("stored-encrypted-key");
        when(aiIntegrationRepository.findById(7L)).thenReturn(Optional.of(existing));
        AiIntegration changed = new AiIntegration();
        changed.setId(7L);
        changed.setProviderType(AiProviderType.OLLAMA);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> ollamaService().save(changed));

        assertEquals("Enter a new API key or explicitly clear the stored key when changing providers", error.getMessage());
        verifyNoInteractions(encryptionService);
        verify(aiIntegrationRepository, never()).save(any());
    }

    @Test
    void save_providerChangeWithoutStoredKeyNeedsNoClear() {
        AiIntegration existing = new AiIntegration();
        existing.setProviderType(AiProviderType.LLAMACPP);
        when(aiIntegrationRepository.findById(7L)).thenReturn(Optional.of(existing));
        when(aiIntegrationRepository.save(any(AiIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));
        AiIntegration changed = new AiIntegration();
        changed.setId(7L);
        changed.setProviderType(AiProviderType.OLLAMA);

        AiIntegration saved = ollamaService().save(changed);

        assertEquals(AiProviderType.OLLAMA, saved.getProviderType());
        assertNull(saved.getApiKey());
        verifyNoInteractions(encryptionService);
    }

    @Test
    void save_switchToKeylessOllamaWithExplicitClearSavesWithoutACredential() {
        AiIntegration changed = new AiIntegration();
        changed.setId(7L);
        changed.setProviderType(AiProviderType.OLLAMA);
        changed.setApiUrl("http://localhost:11434");
        changed.setModel("local-model");
        changed.setApiKey("");
        when(aiIntegrationRepository.save(any(AiIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AiIntegration saved = ollamaService().save(changed, true);

        assertEquals(AiProviderType.OLLAMA, saved.getProviderType());
        assertNull(saved.getApiKey());
        verifyNoInteractions(encryptionService);
    }

    @ParameterizedTest
    @NullSource
    // Only Ollama is registered in ollamaService(), so OpenRouter stands in for an unregistered provider.
    @EnumSource(value = AiProviderType.class, names = "OPENROUTER")
    void save_requiresARegisteredProvider(AiProviderType providerType) {
        AiIntegration integration = new AiIntegration();
        integration.setProviderType(providerType);

        assertThrows(IllegalArgumentException.class, () -> ollamaService().save(integration));

        verifyNoInteractions(aiIntegrationRepository, encryptionService);
    }

    private AiIntegrationService ollamaService() {
        return new AiIntegrationService(aiIntegrationRepository, encryptionService,
                new AiProviderRegistry(List.of(new OllamaProviderMetadata(null))), concurrencyLimiter,
                creditCooldown);
    }

    @Test
    void save_replacementKeyWinsOverClearAndDoesNotReadTheOldProviderKey() {
        AiIntegration integration = new AiIntegration();
        integration.setId(7L);
        integration.setProviderType(AiProviderType.OPENROUTER);
        integration.setApiKey("new-provider-key");
        when(encryptionService.encrypt("new-provider-key")).thenReturn("new-ciphertext");
        when(aiIntegrationRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        assertEquals("new-ciphertext", aiIntegrationService.save(integration, true).getApiKey());

        verify(provider).validateConfiguration(integration, "new-provider-key");
        verify(aiIntegrationRepository, never()).findById(anyLong());
        verify(encryptionService, never()).decrypt(any());
    }

    @Test
    void save_clearApiKey_removesStoredKey() {
        AiIntegration integration = new AiIntegration();
        integration.setId(7L);
        integration.setApiKey("");
        when(aiIntegrationRepository.save(any(AiIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AiIntegration result = aiIntegrationService.save(integration, true);

        assertNull(result.getApiKey());
        verify(aiIntegrationRepository, never()).findById(anyLong());
        verify(encryptionService, never()).encrypt(anyString());
    }

    @Test
    void save_releasesTheCooldownOfTheSavedIntegration() {
        AiIntegration integration = new AiIntegration();
        integration.setId(7L);
        integration.setApiKey("");
        AiIntegration existing = new AiIntegration();
        existing.setApiKey("stored-encrypted-key");
        when(aiIntegrationRepository.findById(7L)).thenReturn(Optional.of(existing));
        when(aiIntegrationRepository.save(any(AiIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        aiIntegrationService.save(integration);

        verify(creditCooldown).clear(7L);
    }

    @Test
    void save_anIntegrationWithoutStoredIdReleasesNoCooldown() {
        AiIntegration integration = new AiIntegration();
        integration.setApiKey(null);
        when(aiIntegrationRepository.save(any(AiIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        aiIntegrationService.save(integration);

        verifyNoInteractions(creditCooldown);
    }

    @Test
    void save_nullApiKey_staysNull() {
        AiIntegration integration = new AiIntegration();
        integration.setApiKey(null);
        when(aiIntegrationRepository.save(any(AiIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AiIntegration result = aiIntegrationService.save(integration);

        assertNull(result.getApiKey());
        verify(encryptionService, never()).encrypt(anyString());
    }

    @Test
    void decryptApiKey_callsDecrypt() {
        AiIntegration integration = new AiIntegration();
        integration.setApiKey("encrypted-value");
        when(encryptionService.decrypt("encrypted-value")).thenReturn("plain-api-key");

        String result = aiIntegrationService.decryptApiKey(integration);

        assertEquals("plain-api-key", result);
        verify(encryptionService).decrypt("encrypted-value");
    }

    @Test
    void decryptApiKey_nullKey_returnsNull() {
        AiIntegration integration = new AiIntegration();
        integration.setApiKey(null);

        String result = aiIntegrationService.decryptApiKey(integration);

        assertNull(result);
        verify(encryptionService, never()).decrypt(anyString());
    }

    @Test
    void deleteById_delegatesToRepository() {
        aiIntegrationService.deleteById(1L);

        verify(concurrencyLimiter).forget(1L);

        verify(aiIntegrationRepository).deleteById(1L);
    }

    @Test
    void cloneIntegration_copiesTheConfigurationAndTheEncryptedKey() {
        AiIntegration source = new AiIntegration();
        source.setId(7L);
        source.setName("GPT-4o");
        source.setProviderType(AiProviderType.OPENAI);
        source.setApiUrl("https://api.openai.com");
        source.setApiKey("stored-ciphertext");
        source.setApiVersion("2024-01-01");
        source.setModel("gpt-4o");
        source.setMaxTokens(8000);
        source.setContextWindowTokens(128_000);
        source.setModelFlavor("no_reasoning");
        source.setParallelWorkerLimit(3);
        source.setPromptCachingEnabled(false);
        source.setUseLegacyToolCalling(true);
        source.setPriceInputPerMtok(new BigDecimal("2.5"));
        source.setPriceOutputPerMtok(new BigDecimal("10"));
        when(aiIntegrationRepository.findById(7L)).thenReturn(Optional.of(source));
        when(aiIntegrationRepository.save(any(AiIntegration.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        AiIntegration clone = aiIntegrationService.cloneIntegration(7L);

        assertNotSame(source, clone);
        assertNull(clone.getId());
        assertEquals("Copy of GPT-4o", clone.getName());
        assertEquals(AiProviderType.OPENAI, clone.getProviderType());
        assertEquals("https://api.openai.com", clone.getApiUrl());
        assertEquals("gpt-4o", clone.getModel());
        assertEquals("2024-01-01", clone.getApiVersion());
        assertEquals(8000, clone.getMaxTokens());
        assertEquals(128_000, clone.getContextWindowTokens());
        assertEquals("no_reasoning", clone.getModelFlavor());
        assertEquals(3, clone.getParallelWorkerLimit());
        assertFalse(clone.isPromptCachingEnabled());
        assertTrue(clone.isUseLegacyToolCalling());
        assertEquals(new BigDecimal("2.5"), clone.getPriceInputPerMtok());
        assertEquals(new BigDecimal("10"), clone.getPriceOutputPerMtok());
        // The key is carried over as ciphertext: decrypting and re-encrypting a
        // working credential would corrupt it.
        assertEquals("stored-ciphertext", clone.getApiKey());
        verify(encryptionService, never()).encrypt(anyString());
        verify(encryptionService, never()).decrypt(anyString());
    }

    @Test
    void cloneIntegration_disambiguatesTheCopyName() {
        AiIntegration source = new AiIntegration();
        source.setId(7L);
        source.setName("GPT-4o");
        when(aiIntegrationRepository.findById(7L)).thenReturn(Optional.of(source));
        when(aiIntegrationRepository.existsByName("Copy of GPT-4o")).thenReturn(true);
        when(aiIntegrationRepository.existsByName("Copy of GPT-4o (2)")).thenReturn(true);
        when(aiIntegrationRepository.save(any(AiIntegration.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        AiIntegration clone = aiIntegrationService.cloneIntegration(7L);

        assertEquals("Copy of GPT-4o (3)", clone.getName());
    }

    @Test
    void cloneIntegration_unknownId_throws() {
        when(aiIntegrationRepository.findById(404L)).thenReturn(Optional.empty());

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> aiIntegrationService.cloneIntegration(404L));

        assertTrue(ex.getMessage().contains("not found"));
        verify(aiIntegrationRepository, never()).save(any(AiIntegration.class));
    }

    // --- Fallback integration (#767) ---

    private static AiIntegration integration(Long id, String name, AiProviderType type, boolean legacyTools) {
        AiIntegration integration = new AiIntegration();
        integration.setId(id);
        integration.setName(name);
        integration.setProviderType(type);
        integration.setUseLegacyToolCalling(legacyTools);
        return integration;
    }

    private static AiIntegration reference(Long id) {
        AiIntegration reference = new AiIntegration();
        reference.setId(id);
        return reference;
    }

    @Test
    void save_fallbackOfAnotherProviderWithTheSameToolModeIsStoredAsTheStoredRow() {
        AiIntegration reserve = integration(2L, "Reserve", AiProviderType.OPENAI, false);
        when(aiIntegrationRepository.findById(2L)).thenReturn(Optional.of(reserve));
        when(aiIntegrationRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        AiIntegration main = integration(null, "Main", AiProviderType.ANTHROPIC, false);
        main.setApiKey("key");
        main.setFallbackIntegration(reference(2L));

        AiIntegration saved = aiIntegrationService.save(main);

        assertSame(reserve, saved.getFallbackIntegration());
    }

    @Test
    void save_refusesAFallbackWithAnotherToolCallingMode() {
        when(aiIntegrationRepository.findById(2L))
                .thenReturn(Optional.of(integration(2L, "Legacy", AiProviderType.OPENAI, true)));
        AiIntegration main = integration(null, "Main", AiProviderType.ANTHROPIC, false);
        main.setFallbackIntegration(reference(2L));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> aiIntegrationService.save(main));

        assertTrue(e.getMessage().contains("tool-calling mode"), e.getMessage());
        verify(aiIntegrationRepository, never()).save(any());
    }

    @Test
    void save_llamaCppCountsAsLegacyToolCalling() {
        // llama.cpp ignores the switch and always speaks the legacy protocol.
        when(aiIntegrationRepository.findById(2L))
                .thenReturn(Optional.of(integration(2L, "Local", AiProviderType.LLAMACPP, false)));
        AiIntegration main = integration(null, "Main", AiProviderType.OPENAI, false);
        main.setFallbackIntegration(reference(2L));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> aiIntegrationService.save(main));
        assertTrue(e.getMessage().contains("tool-calling mode"), e.getMessage());
    }

    @Test
    void save_refusesItselfAsFallback() {
        AiIntegration stored = integration(1L, "Main", AiProviderType.ANTHROPIC, false);
        when(aiIntegrationRepository.findById(1L)).thenReturn(Optional.of(stored));
        AiIntegration main = integration(1L, "Main", AiProviderType.ANTHROPIC, false);
        main.setFallbackIntegration(reference(1L));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> aiIntegrationService.save(main));

        assertTrue(e.getMessage().contains("cycle"), e.getMessage());
        verify(aiIntegrationRepository, never()).save(any());
    }

    @Test
    void save_refusesAChainThatLeadsBack() {
        // A -> B, and B already falls back to A.
        AiIntegration storedA = integration(1L, "A", AiProviderType.ANTHROPIC, false);
        AiIntegration storedB = integration(2L, "B", AiProviderType.ANTHROPIC, false);
        storedB.setFallbackIntegration(storedA);
        when(aiIntegrationRepository.findById(1L)).thenReturn(Optional.of(storedA));
        when(aiIntegrationRepository.findById(2L)).thenReturn(Optional.of(storedB));
        AiIntegration a = integration(1L, "A", AiProviderType.ANTHROPIC, false);
        a.setFallbackIntegration(reference(2L));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> aiIntegrationService.save(a));
        assertTrue(e.getMessage().contains("cycle"), e.getMessage());
        verify(aiIntegrationRepository, never()).save(any());
    }

    @Test
    void save_refusesAFallbackThatNoLongerExists() {
        when(aiIntegrationRepository.findById(9L)).thenReturn(Optional.empty());
        AiIntegration main = integration(null, "Main", AiProviderType.ANTHROPIC, false);
        main.setFallbackIntegration(reference(9L));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> aiIntegrationService.save(main));
        assertTrue(e.getMessage().contains("no longer exists"), e.getMessage());
    }

    @Test
    void save_refusesAToolModeChangeThatBreaksAnIntegrationUsingThisOneAsFallback() {
        AiIntegration user = integration(1L, "Main", AiProviderType.ANTHROPIC, false);
        when(aiIntegrationRepository.findByFallbackIntegrationId(2L)).thenReturn(List.of(user));
        when(aiIntegrationRepository.findById(2L))
                .thenReturn(Optional.of(integration(2L, "Reserve", AiProviderType.OPENAI, false)));
        AiIntegration reserve = integration(2L, "Reserve", AiProviderType.OPENAI, true);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> aiIntegrationService.save(reserve));

        assertTrue(e.getMessage().contains("Main"), e.getMessage());
        verify(aiIntegrationRepository, never()).save(any());
    }
}
