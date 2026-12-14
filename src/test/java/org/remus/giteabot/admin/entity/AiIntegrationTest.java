package org.remus.giteabot.admin.entity;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.EntityCopyFixture;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** {@link AiIntegration#copy}: a new column must either be copied or be excluded below on purpose. */
class AiIntegrationTest {

    @Test
    void copy_keepsEverythingButTheIdentity() {
        AiIntegration source = EntityCopyFixture.fillEveryField(new AiIntegration(), Map.of());

        AiIntegration copy = source.copy();

        EntityCopyFixture.assertCopiedExcept(source, copy, Set.of("id", "createdAt", "updatedAt"));
        assertEquals(source.getApiKey(), copy.getApiKey());
    }
}
