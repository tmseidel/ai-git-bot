package org.remus.giteabot.prworkflow.config.entity;

import org.junit.jupiter.api.Test;
import org.remus.giteabot.EntityCopyFixture;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

/** {@link WorkflowSelection#copyFor}: a new column must either be copied or be excluded below on purpose. */
class WorkflowSelectionTest {

    @Test
    void copyFor_copiesTheParametersIntoTheCopy() {
        WorkflowSelection source = EntityCopyFixture.fillEveryField(new WorkflowSelection(), Map.of());
        Map<String, String> params = new LinkedHashMap<>();
        params.put("maxRounds", "5");
        params.put("language", "de");
        source.replaceParams(params);
        WorkflowConfiguration owner = new WorkflowConfiguration();

        WorkflowSelection copy = source.copyFor(owner);

        EntityCopyFixture.assertCopiedExcept(source, copy, Set.of("id", "configuration", "params"));
        assertSame(owner, copy.getConfiguration());
        assertEquals(params, copy.getParamsMap());
        copy.getParams().forEach(param -> assertSame(copy, param.getSelection()));
        assertNotSame(source.getParams().get(0), copy.getParams().get(0));
    }
}
