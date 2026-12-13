package org.remus.giteabot.systemsettings.entity;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.EntityCopyFixture;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;

/** {@link SystemPrompt#copy}: a new column must either be copied or be excluded below on purpose. */
class SystemPromptTest {

    @Test
    void copy_keepsEveryPromptButNotTheDefaultFlag() {
        SystemPrompt source = EntityCopyFixture.fillEveryField(new SystemPrompt(),
                Map.of("defaultEntry", true));

        SystemPrompt copy = source.copy();

        EntityCopyFixture.assertCopiedExcept(source, copy,
                Set.of("id", "defaultEntry", "createdAt", "updatedAt"));
        assertFalse(copy.isDefaultEntry());
    }
}
