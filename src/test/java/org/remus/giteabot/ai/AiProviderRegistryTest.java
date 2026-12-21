package org.remus.giteabot.ai;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.TestRestClientBuilders;
import org.remus.giteabot.ai.google.GoogleAiProviderMetadata;
import org.remus.giteabot.ai.llamacpp.LlamaCppProviderMetadata;
import org.remus.giteabot.ai.model.AiProviderType;
import org.remus.giteabot.ai.model.ModelFlavor;
import org.remus.giteabot.ai.ollama.OllamaProviderMetadata;
import org.remus.giteabot.ai.openai.OpenAiProviderMetadata;
import org.remus.giteabot.config.OpenAiProperties;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiProviderRegistryTest {

    @Test
    void providerTypesFollowEnumOrderRegardlessOfRegistrationOrder() {
        AiProviderRegistry registry = new AiProviderRegistry(List.of(
                new OllamaProviderMetadata(TestRestClientBuilders.aiFresh()),
                new GoogleAiProviderMetadata(TestRestClientBuilders.aiFresh())
        ));

        assertEquals(List.of(AiProviderType.GOOGLE, AiProviderType.OLLAMA), registry.getProviderTypes());
        assertEquals(List.of(AiProviderType.GOOGLE, AiProviderType.OLLAMA),
                List.copyOf(registry.getDefaultApiUrls().keySet()));
    }

    @Test
    @SuppressWarnings("removal")
    void deprecatedLlamaCppProviderStaysResolvable() {
        AiProviderRegistry registry = new AiProviderRegistry(List.of(
                new LlamaCppProviderMetadata(TestRestClientBuilders.aiFresh()),
                new OpenAiProviderMetadata(TestRestClientBuilders.aiFresh(), new OpenAiProperties())
        ));

        assertTrue(registry.isDeprecated(AiProviderType.LLAMACPP));
        assertFalse(registry.isDeprecated(AiProviderType.OPENAI));
        assertFalse(registry.isDeprecated(AiProviderType.ANTHROPIC), "unregistered types are not deprecated");
        // Existing integrations keep resolving their provider and building a client.
        assertTrue(registry.getProvider(AiProviderType.LLAMACPP).isPresent());
        assertTrue(registry.getProviderTypes().contains(AiProviderType.LLAMACPP));
    }

    @Test
    void googleMetadataExposesApiKeyRequirement() {
        AiProviderRegistry registry = new AiProviderRegistry(List.of(
                new GoogleAiProviderMetadata(TestRestClientBuilders.aiFresh()),
                new OllamaProviderMetadata(TestRestClientBuilders.aiFresh())
        ));

        assertTrue(registry.getApiKeyRequirements().get(AiProviderType.GOOGLE));
        assertFalse(registry.getApiKeyRequirements().get(AiProviderType.OLLAMA));

        // Providers without flavor support expose an empty list (form hides the field).
        assertTrue(registry.getFlavors().get(AiProviderType.GOOGLE).isEmpty());
        assertTrue(registry.getFlavors().get(AiProviderType.OLLAMA).isEmpty());
    }

    @Test
    void registryExposesProviderFlavors_forOpenAi() {
        AiProviderRegistry registry = new AiProviderRegistry(List.of(
                new OpenAiProviderMetadata(TestRestClientBuilders.aiFresh(),
                        new OpenAiProperties())
        ));

        List<ModelFlavor> flavors = registry.getFlavors().get(AiProviderType.OPENAI);
        assertEquals(2, flavors.size());
        assertEquals("standard", flavors.get(0).id());
        assertEquals("no_reasoning", flavors.get(1).id());
        // Each flavor is stamped with its provider type so ids are unique across providers.
        assertEquals(AiProviderType.OPENAI, flavors.get(0).providerType());
        assertEquals(AiProviderType.OPENAI, flavors.get(1).providerType());
    }
}
