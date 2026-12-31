package org.remus.giteabot.admin;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.admin.entity.GitIntegration;
import org.remus.giteabot.systemsettings.BotToolConfigurationRepository;
import org.remus.giteabot.systemsettings.entity.BotToolConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class BotServiceTest {

    @Mock
    private BotRepository botRepository;

    @Mock
    private BotToolConfigurationRepository botToolConfigurationRepository;

    @Mock
    private EncryptionService encryptionService;

    @Mock
    private GitIntegrationRepository gitIntegrationRepository;

    @Mock private EntityManager entityManager;

    @InjectMocks
    private BotService botService;

    private BotToolConfiguration defaultConfig;

    @BeforeEach
    void setUp() {
        defaultConfig = new BotToolConfiguration();
        defaultConfig.setId(1L);
        defaultConfig.setName("Default");
        defaultConfig.setDefaultEntry(true);
        lenient().when(gitIntegrationRepository.findByIdForUpdate(any()))
                .thenReturn(Optional.of(new GitIntegration()));
    }

    private Bot newBotWithDefaultToolConfig() {
        Bot bot = TestBots.withIntegrations(new Bot());
        bot.setToolConfiguration(defaultConfig);
        return bot;
    }

    @Test
    void save_generatesWebhookSecret_whenNull() {
        Bot bot = newBotWithDefaultToolConfig();
        bot.setWebhookSecret(null);
        when(botRepository.save(any(Bot.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Bot result = botService.save(bot);

        assertNotNull(result.getWebhookSecret());
        // UUID format: 8-4-4-4-12 hex characters
        assertTrue(result.getWebhookSecret().matches(
                "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));
        verify(botRepository).save(bot);
    }

    @Test
    void save_keepsASupportedLanguageAndStoresBlankAsNotSet() {
        when(botRepository.save(any(Bot.class))).thenAnswer(invocation -> invocation.getArgument(0));
        Bot polish = newBotWithDefaultToolConfig();
        polish.setLanguage("pl");
        Bot blank = newBotWithDefaultToolConfig();
        blank.setLanguage("  ");

        assertEquals("pl", botService.save(polish).getLanguage());
        assertNull(botService.save(blank).getLanguage());
    }

    @Test
    void save_refusesAnUnsupportedLanguage() {
        Bot bot = newBotWithDefaultToolConfig();
        bot.setLanguage("it");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> botService.save(bot));

        assertTrue(error.getMessage().contains("it"));
        verify(botRepository, never()).save(any(Bot.class));
    }

    @Test
    void save_keepsExistingWebhookSecret() {
        Bot bot = newBotWithDefaultToolConfig();
        bot.setWebhookSecret("existing-secret");
        when(botRepository.save(any(Bot.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Bot result = botService.save(bot);

        assertEquals("existing-secret", result.getWebhookSecret());
    }

    @Test
    void save_encryptsWebhookSigningSecret() {
        Bot bot = newBotWithDefaultToolConfig();
        bot.setWebhookSigningSecret("plain-signing-secret");
        when(encryptionService.encrypt("plain-signing-secret")).thenReturn("encrypted-signing-secret");
        when(botRepository.save(any(Bot.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Bot result = botService.save(bot);

        assertEquals("encrypted-signing-secret", result.getWebhookSigningSecret());
        verify(encryptionService).encrypt("plain-signing-secret");
    }

    @Test
    void save_keepsStoredWebhookSigningSecretWhenUpdateLeavesItBlank() {
        Bot bot = newBotWithDefaultToolConfig();
        bot.setId(1L);
        bot.setWebhookSigningSecret(" ");
        Bot existing = new Bot();
        existing.setWebhookSigningSecret("encrypted-signing-secret");
        when(botRepository.findById(1L)).thenReturn(Optional.of(existing));
        when(botRepository.save(any(Bot.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Bot result = botService.save(bot);

        assertEquals("encrypted-signing-secret", result.getWebhookSigningSecret());
        verify(encryptionService, never()).encrypt(anyString());
    }

    @Test
    void save_clearsStoredWebhookSigningSecretWhenClearRequested() {
        Bot bot = newBotWithDefaultToolConfig();
        bot.setId(1L);
        bot.setWebhookSigningSecret(" ");
        when(botRepository.save(any(Bot.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Bot result = botService.save(bot, true);

        assertNull(result.getWebhookSigningSecret());
        verify(encryptionService, never()).encrypt(anyString());
        verify(botRepository, never()).findById(1L);
    }

    @Test
    void save_newSecretWinsEvenWhenClearRequested() {
        Bot bot = newBotWithDefaultToolConfig();
        bot.setId(1L);
        bot.setWebhookSigningSecret("plain-signing-secret");
        when(encryptionService.encrypt("plain-signing-secret")).thenReturn("encrypted-signing-secret");
        when(botRepository.save(any(Bot.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Bot result = botService.save(bot, true);

        assertEquals("encrypted-signing-secret", result.getWebhookSigningSecret());
        verify(encryptionService).encrypt("plain-signing-secret");
    }

    @Test
    void getDecryptedWebhookSigningSecret_decryptsStoredSecret() {
        Bot bot = TestBots.withIntegrations(new Bot());
        bot.setWebhookSigningSecret("encrypted-signing-secret");
        when(encryptionService.decrypt("encrypted-signing-secret")).thenReturn("plain-signing-secret");

        String result = botService.getDecryptedWebhookSigningSecret(bot);

        assertEquals("plain-signing-secret", result);
        verify(encryptionService).decrypt("encrypted-signing-secret");
    }

    @Test
    void save_assignsDefaultToolConfiguration_whenMissing() {
        Bot bot = TestBots.withIntegrations(new Bot());
        bot.setWebhookSecret("existing-secret");
        when(botToolConfigurationRepository.findByDefaultEntryTrue())
                .thenReturn(Optional.of(defaultConfig));
        when(botRepository.save(any(Bot.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Bot result = botService.save(bot);

        assertSame(defaultConfig, result.getToolConfiguration());
        verify(botToolConfigurationRepository).findByDefaultEntryTrue();
    }

    @Test
    void save_failsFast_whenNoToolConfigurationAndNoDefault() {
        Bot bot = TestBots.withIntegrations(new Bot());
        bot.setWebhookSecret("existing-secret");
        when(botToolConfigurationRepository.findByDefaultEntryTrue())
                .thenReturn(Optional.empty());

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> botService.save(bot));
        assertTrue(ex.getMessage().contains("No tool configuration"),
                "Expected fail-fast message, got: " + ex.getMessage());
        verify(botRepository, never()).save(any(Bot.class));
    }

    @Test
    void incrementWebhookCallCount_incrementsAndSetsTimestamp() {
        Bot bot = TestBots.withIntegrations(new Bot());
        bot.setId(42L);
        bot.setWebhookCallCount(5);
        when(botRepository.incrementWebhookCallCount(any(), any())).thenReturn(1);

        botService.incrementWebhookCallCount(bot);

        assertEquals(6, bot.getWebhookCallCount());
        assertNotNull(bot.getLastWebhookAt());
        verify(botRepository).incrementWebhookCallCount(bot.getId(), bot.getLastWebhookAt());
    }

    @Test
    void incrementWebhookCallCount_missingRowIsReportedNotDroppedSilently(CapturedOutput output) {
        Bot bot = TestBots.withIntegrations(new Bot());
        bot.setId(42L);
        bot.setWebhookCallCount(5);
        when(botRepository.incrementWebhookCallCount(any(), any())).thenReturn(0);

        botService.incrementWebhookCallCount(bot);

        assertTrue(output.getOut().contains("webhook call count"));
        assertTrue(output.getOut().contains("42"));
        assertEquals(5, bot.getWebhookCallCount());
        assertNull(bot.getLastWebhookAt());
    }

    @Test
    void recordError_setsErrorInfo() {
        Bot bot = TestBots.withIntegrations(new Bot());
        bot.setId(42L);
        when(botRepository.recordError(any(), any(), any())).thenReturn(1);

        botService.recordError(bot, "Something went wrong");

        assertEquals("Something went wrong", bot.getLastErrorMessage());
        assertNotNull(bot.getLastErrorAt());
        verify(botRepository).recordError(bot.getId(), "Something went wrong", bot.getLastErrorAt());
    }

    @Test
    void recordError_missingRowIsReportedNotDroppedSilently(CapturedOutput output) {
        Bot bot = TestBots.withIntegrations(new Bot());
        bot.setId(42L);
        when(botRepository.recordError(any(), any(), any())).thenReturn(0);

        botService.recordError(bot, "Something went wrong");

        assertTrue(output.getOut().contains("last error"));
        assertTrue(output.getOut().contains("42"));
        assertNull(bot.getLastErrorMessage());
        assertNull(bot.getLastErrorAt());
    }

    @Test
    void findByWebhookSecret_delegatesToRepository() {
        Bot bot = TestBots.withIntegrations(new Bot());
        bot.setWebhookSecret("test-secret");
        when(botRepository.findByWebhookSecret("test-secret")).thenReturn(Optional.of(bot));

        Optional<Bot> result = botService.findByWebhookSecret("test-secret");

        assertTrue(result.isPresent());
        assertEquals("test-secret", result.get().getWebhookSecret());
        verify(botRepository).findByWebhookSecret("test-secret");
    }

    @Test
    void cloneBot_copiesTheConfigurationButStartsWithoutRuntimeState() {
        Bot source = newBotWithDefaultToolConfig();
        source.setId(7L);
        source.setName("Reviewer");
        source.setWebhookSecret("source-webhook-secret");
        source.setWebhookSigningSecret("stored-signing-secret-ciphertext");
        source.setEnabled(true);
        source.setRunOnPrCreation(true);
        source.setRunOnIssueCreation(true);
        source.setBranchFilter("releases/*");
        source.setSourceBranchFilter("feature/*");
        source.setUserWhitelist("alice");
        source.setLanguage("de");
        source.setWebhookCallCount(12);
        source.setAiTokensSent(100);
        source.setAiTokensReceived(200);
        source.setLastErrorMessage("boom");
        when(botRepository.findByIdWithIntegrations(7L)).thenReturn(Optional.of(source));
        when(botRepository.save(any(Bot.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Bot clone = botService.cloneBot(7L);

        assertNotSame(source, clone);
        assertNull(clone.getId());
        assertEquals("Copy of Reviewer", clone.getName());
        assertEquals(defaultConfig, clone.getToolConfiguration());
        // Disabled until the operator registers the copy's own webhook.
        assertFalse(clone.isEnabled());
        assertTrue(clone.isRunOnPrCreation());
        assertTrue(clone.isRunOnIssueCreation());
        assertEquals("releases/*", clone.getBranchFilter());
        assertEquals("feature/*", clone.getSourceBranchFilter());
        assertEquals("alice", clone.getUserWhitelist());
        assertEquals("de", clone.getLanguage());
        // A copy needs its own webhook: the path secret is regenerated and the
        // one-way signing secret is left for the operator to set.
        assertNotNull(clone.getWebhookSecret());
        assertNotEquals("source-webhook-secret", clone.getWebhookSecret());
        assertNull(clone.getWebhookSigningSecret());
        assertEquals(0, clone.getWebhookCallCount());
        assertEquals(0, clone.getAiTokensSent());
        assertEquals(0, clone.getAiTokensReceived());
        assertNull(clone.getLastErrorMessage());
        verify(encryptionService, never()).encrypt(anyString());
    }

    @Test
    void cloneBot_disambiguatesTheCopyName() {
        Bot source = newBotWithDefaultToolConfig();
        source.setId(7L);
        source.setName("Reviewer");
        when(botRepository.findByIdWithIntegrations(7L)).thenReturn(Optional.of(source));
        when(botRepository.existsByName("Copy of Reviewer")).thenReturn(true);
        when(botRepository.save(any(Bot.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Bot clone = botService.cloneBot(7L);

        assertEquals("Copy of Reviewer (2)", clone.getName());
    }

    @Test
    void cloneBot_unknownId_throws() {
        when(botRepository.findByIdWithIntegrations(404L)).thenReturn(Optional.empty());

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> botService.cloneBot(404L));

        assertTrue(ex.getMessage().contains("not found"));
        verify(botRepository, never()).save(any(Bot.class));
    }
}
