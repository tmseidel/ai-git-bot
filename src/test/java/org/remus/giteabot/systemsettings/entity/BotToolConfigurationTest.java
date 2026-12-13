package org.remus.giteabot.systemsettings.entity;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.EntityCopyFixture;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

/** {@link BotToolConfiguration#copy}: a new column must either be copied or be excluded below on purpose. */
class BotToolConfigurationTest {

    @Test
    void copy_copiesEverySelectionIntoTheCopy() {
        BotToolConfiguration source = EntityCopyFixture.fillEveryField(new BotToolConfiguration(),
                Map.of("defaultEntry", true));
        BotToolSelection selection = new BotToolSelection();
        selection.setConfiguration(source);
        selection.setToolName("read_file");
        selection.setToolKind("FILE");
        source.getSelectedTools().add(selection);

        BotToolConfiguration copy = source.copy();

        EntityCopyFixture.assertCopiedExcept(source, copy,
                Set.of("id", "defaultEntry", "createdAt", "updatedAt", "selectedTools"));
        assertFalse(copy.isDefaultEntry());
        assertEquals(1, copy.getSelectedTools().size());
        BotToolSelection copied = copy.getSelectedTools().get(0);
        assertNotSame(selection, copied);
        assertSame(copy, copied.getConfiguration());
        assertEquals("read_file", copied.getToolName());
        assertEquals("FILE", copied.getToolKind());
    }
}
