package org.remus.giteabot.systemsettings.entity;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.EntityCopyFixture;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertSame;

/** {@link BotToolSelection#copyFor}: a new column must either be copied or be excluded below on purpose. */
class BotToolSelectionTest {

    @Test
    void copyFor_keepsEverythingButTheIdentityAndOwner() {
        BotToolSelection source = EntityCopyFixture.fillEveryField(new BotToolSelection(), Map.of());
        BotToolConfiguration owner = new BotToolConfiguration();

        BotToolSelection copy = source.copyFor(owner);

        EntityCopyFixture.assertCopiedExcept(source, copy, Set.of("id", "configuration"));
        assertSame(owner, copy.getConfiguration());
    }
}
