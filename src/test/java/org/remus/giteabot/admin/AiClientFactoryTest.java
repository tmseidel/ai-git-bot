package org.remus.giteabot.admin;

import org.remus.giteabot.admin.entity.AiIntegration;
import org.remus.giteabot.admin.entity.Bot;
import org.remus.giteabot.ai.model.AiProviderType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.remus.giteabot.TestRestClientBuilders;
import org.remus.giteabot.ai.AiClient;
import org.remus.giteabot.ai.AiProviderRegistry;
import org.remus.giteabot.ai.LanguageInstructionAiClient;
import org.remus.giteabot.ai.ProviderRetryNotifier;
import org.remus.giteabot.ai.RetryAiClient;
import org.remus.giteabot.ai.anthropic.AnthropicAiClient;
import org.remus.giteabot.ai.anthropic.AnthropicProviderMetadata;
import org.remus.giteabot.ai.google.GoogleAiClient;
import org.remus.giteabot.ai.google.GoogleAiProviderMetadata;
import org.remus.giteabot.ai.llamacpp.LlamaCppClient;
import org.remus.giteabot.ai.llamacpp.LlamaCppProviderMetadata;
import org.remus.giteabot.ai.ollama.OllamaClient;
import org.remus.giteabot.ai.ollama.OllamaProviderMetadata;
import org.remus.giteabot.ai.openai.OpenAiClient;
import org.remus.giteabot.ai.openai.OpenAiProviderMetadata;
import org.remus.giteabot.aiusage.AiUsageService;
import org.remus.giteabot.config.AiFallbackProperties;
import org.remus.giteabot.config.AiRetryProperties;
import org.remus.giteabot.config.AiUsageProperties;
import org.remus.giteabot.config.AnthropicExtendedThinkingProperties;
import org.remus.giteabot.config.BotLanguages;
import org.remus.giteabot.config.OpenAiProperties;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AiClientFactoryTest {

    @Mock
    private AiIntegrationService aiIntegrationService;

    @Mock
    private AiUsageService aiUsageService;

    private AiClientFactory aiClientFactory;

    private final AiCreditCooldown creditCooldown = new AiCreditCooldown(new AiFallbackProperties());

    @BeforeEach
    void setUp() {
        // Create real provider registry with all providers
        AiProviderRegistry providerRegistry = new AiProviderRegistry(List.of(
                new AnthropicProviderMetadata(TestRestClientBuilders.aiFresh(), new AnthropicExtendedThinkingProperties()),
                new OpenAiProviderMetadata(TestRestClientBuilders.aiFresh(), new OpenAiProperties()),
                new GoogleAiProviderMetadata(TestRestClientBuilders.aiFresh()),
                new OllamaProviderMetadata(TestRestClientBuilders.aiFresh()),
                new LlamaCppProviderMetadata(TestRestClientBuilders.aiFresh())
        ));
        aiClientFactory = new AiClientFactory(aiIntegrationService, providerRegistry, aiUsageService,
                new AiUsageProperties(), new AiRetryProperties(), noRetryNotifier(), creditCooldown);
    }

    private static ProviderRetryNotifier noRetryNotifier() {
        return new ProviderRetryNotifier() {
            @Override
            public void retryScheduled(Event event) {
            }

            @Override
            public void retriesExhausted(Event event) {
            }
        };
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("providersWithApiKey")
    void getClient_createsProviderClientWithDecryptedApiKey(AiProviderType providerType, String apiKey,
                                                             Class<? extends AiClient> expectedClient) {
        AiIntegration integration = createIntegration(providerType, apiKey);
        when(aiIntegrationService.decryptApiKey(integration)).thenReturn(apiKey);

        AiClient client = aiClientFactory.getClient(integration);
        assertInstanceOf(expectedClient, unwrap(client));
    }

    static Stream<Arguments> providersWithApiKey() {
        return Stream.of(
                Arguments.of(AiProviderType.ANTHROPIC, "sk-test", AnthropicAiClient.class),
                Arguments.of(AiProviderType.OPENAI, "sk-test", OpenAiClient.class),
                Arguments.of(AiProviderType.GOOGLE, "google-key", GoogleAiClient.class));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("localProviders")
    void getClient_localProvider_createsClientWithoutDecryptingApiKey(AiProviderType providerType,
                                                                       Class<? extends AiClient> expectedClient) {
        AiIntegration integration = createIntegration(providerType, null);
        // Local providers don't require an API key, so decryptApiKey should not be called

        AiClient client = aiClientFactory.getClient(integration);
        assertInstanceOf(expectedClient, unwrap(client));
        verify(aiIntegrationService, never()).decryptApiKey(any());
    }

    @Test
    void getClient_openAiWithoutStoredKey_buildsAClientWithoutAKey() {
        AiIntegration integration = createIntegration(AiProviderType.OPENAI, null);

        AiClient client = aiClientFactory.getClient(integration);

        assertInstanceOf(OpenAiClient.class, unwrap(client));
        verify(aiIntegrationService, never()).decryptApiKey(any());
    }

    static Stream<Arguments> localProviders() {
        return Stream.of(
                Arguments.of(AiProviderType.OLLAMA, OllamaClient.class),
                Arguments.of(AiProviderType.LLAMACPP, LlamaCppClient.class));
    }

    private static AiClient unwrap(AiClient client) {
        assertInstanceOf(RetryAiClient.class, client);
        return ((RetryAiClient) client).getDelegate();
    }

    @Test
    void getClient_unregisteredProvider_throwsException() {
        AiIntegration integration = createIntegration(AiProviderType.OPENROUTER, null);

        assertThrows(IllegalArgumentException.class, () -> aiClientFactory.getClient(integration));
    }

    @Test
    void getClient_cachesResult_returnsSameInstance() {
        AiIntegration integration = createIntegration(AiProviderType.OLLAMA, null);

        AiClient first = aiClientFactory.getClient(integration);
        AiClient second = aiClientFactory.getClient(integration);
        assertSame(first, second);
    }

    @Test
    void getClient_rebuildsClientWhenUpdatedAtChanges() {
        AiIntegration integration = createIntegration(AiProviderType.OLLAMA, null);

        AiClient first = aiClientFactory.getClient(integration);
        // Simulate configuration update
        integration.setUpdatedAt(Instant.now().plusSeconds(60));
        AiClient second = aiClientFactory.getClient(integration);
        assertNotSame(first, second);
    }

    @Test
    void getClient_withFallback_wrapsTheClientAndLooksTheFallbackUpOnlyWhenNeeded() {
        AiIntegration fallback = createIntegration(AiProviderType.OLLAMA, null);
        fallback.setId(2L);
        AiIntegration integration = createIntegration(AiProviderType.OLLAMA, null);
        integration.setFallbackIntegration(fallback);

        AiClient client = aiClientFactory.getClient(integration);

        assertInstanceOf(FallbackAiClient.class, client);
        // Resolved on a switch, so an edited or deleted fallback is never served from a stale row.
        verify(aiIntegrationService, never()).findById(any());
    }

    /** The context window survives every wrapper: retries, fallback and the bot's language. */
    @Test
    void theClientKnowsTheContextWindowOfTheIntegrationInUse() {
        AiIntegration fallback = createIntegration(AiProviderType.OLLAMA, null);
        fallback.setId(2L);
        fallback.setContextWindowTokens(30_000);
        AiIntegration integration = createIntegration(AiProviderType.OLLAMA, null);
        integration.setContextWindowTokens(100_000);
        integration.setFallbackIntegration(fallback);
        when(aiIntegrationService.findById(2L)).thenReturn(Optional.of(fallback));
        Bot bot = new Bot();
        bot.setLanguage("pl");

        AiClient client = AiClientFactory.inBotLanguage(aiClientFactory.getClient(integration), bot);
        assertEquals(100_000, client.contextWindowTokens());

        creditCooldown.markExhausted(integration.getId(), integration.getUpdatedAt().toEpochMilli());
        assertEquals(30_000, client.contextWindowTokens());
    }

    @Test
    void inBotLanguage_withoutALanguage_returnsTheClientItself() {
        AiClient client = mock(AiClient.class);
        Bot bot = new Bot();

        assertSame(client, AiClientFactory.inBotLanguage(client, bot));
        bot.setLanguage("it");
        assertSame(client, AiClientFactory.inBotLanguage(client, bot));
        assertNull(AiClientFactory.inBotLanguage(null, bot));
    }

    @Test
    void inBotLanguage_withALanguage_appendsTheInstructionToEverySystemPrompt() {
        AiClient client = mock(AiClient.class);
        Bot bot = new Bot();
        bot.setLanguage("pl");

        AiClient decorated = AiClientFactory.inBotLanguage(client, bot);
        decorated.chat(List.of(), "message", List.of(), "system", null);

        assertInstanceOf(LanguageInstructionAiClient.class, decorated);
        verify(client).chat(List.of(), "message", List.of(),
                "system\n\n" + BotLanguages.promptInstruction("pl"), null);
    }

    private AiIntegration createIntegration(AiProviderType providerType, String apiKey) {
        AiIntegration integration = new AiIntegration();
        integration.setId(1L);
        integration.setName("test-" + providerType);
        integration.setProviderType(providerType);
        integration.setApiUrl("http://localhost:8080");
        integration.setApiKey(apiKey);
        integration.setApiVersion("2023-06-01");
        integration.setModel("test-model");
        integration.setMaxTokens(4096);
        integration.setUpdatedAt(Instant.now());
        return integration;
    }
}
