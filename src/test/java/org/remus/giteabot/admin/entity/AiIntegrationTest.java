package org.remus.giteabot.admin.entity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.remus.giteabot.EntityCopyFixture;
import org.remus.giteabot.ai.model.AiProviderType;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AiIntegrationTest {

    @ParameterizedTest
    @CsvSource({
            "OPENROUTER, @preset/team-style, true",
            "OPENROUTER, author/model@preset/team-style, true",
            "OPENROUTER, author/model, false",
            "OPENROUTER, author/model@presets, false",
            "OPENAI, author/model@preset/team-style, false"
    })
    void openRouterPresetModel_requiresOpenRouterAndAPresetReference(AiProviderType provider, String model,
                                                                      boolean expected) {
        AiIntegration integration = new AiIntegration();
        integration.setProviderType(provider);
        integration.setModel(model);

        assertEquals(expected, integration.isOpenRouterPresetModel());
    }

    /** {@link AiIntegration#copy}: a new column must either be copied or be excluded below on purpose. */
    @Test
    void copy_keepsEverythingButTheIdentity() {
        AiIntegration source = EntityCopyFixture.fillEveryField(new AiIntegration(), Map.of());

        AiIntegration copy = source.copy();

        EntityCopyFixture.assertCopiedExcept(source, copy, Set.of("id", "createdAt", "updatedAt"));
        assertEquals(source.getApiKey(), copy.getApiKey());
    }
}
