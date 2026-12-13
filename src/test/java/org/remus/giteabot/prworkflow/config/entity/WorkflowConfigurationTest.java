package org.remus.giteabot.prworkflow.config.entity;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.EntityCopyFixture;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

/** {@link WorkflowConfiguration#copy}: a new column must either be copied or be excluded below on purpose. */
class WorkflowConfigurationTest {

    @Test
    void copy_keepsTheKindAndCopiesEverySelectionIntoTheCopy() {
        WorkflowConfiguration source = EntityCopyFixture.fillEveryField(new WorkflowConfiguration(),
                Map.of("defaultEntry", true));
        WorkflowSelection selection = new WorkflowSelection();
        selection.setConfiguration(source);
        selection.setWorkflowKey("agent-review");
        selection.replaceParams(Map.of("maxRounds", "5"));
        source.getSelectedWorkflows().add(selection);

        WorkflowConfiguration copy = source.copy();

        EntityCopyFixture.assertCopiedExcept(source, copy,
                Set.of("id", "defaultEntry", "createdAt", "updatedAt", "selectedWorkflows"));
        assertFalse(copy.isDefaultEntry());
        assertEquals(1, copy.getSelectedWorkflows().size());
        WorkflowSelection copied = copy.getSelectedWorkflows().get(0);
        assertNotSame(selection, copied);
        assertSame(copy, copied.getConfiguration());
        assertEquals("agent-review", copied.getWorkflowKey());
    }
}
