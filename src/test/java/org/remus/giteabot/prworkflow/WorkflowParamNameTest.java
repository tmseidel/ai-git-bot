package org.remus.giteabot.prworkflow;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WorkflowParamNameTest {

    private enum Mode { NONE, APPROVE, REQUEST_CHANGES }

    private static final WorkflowParamName PARAM = () -> "mode";

    @Test
    void readEnum_matchesTheConstantIgnoringCaseAndWhitespace() {
        assertEquals(Mode.APPROVE, PARAM.readEnum(Map.of("mode", "APPROVE"), Mode.class, Mode.NONE));
        assertEquals(Mode.REQUEST_CHANGES,
                PARAM.readEnum(Map.of("mode", " request_changes "), Mode.class, Mode.NONE));
    }

    @Test
    void readEnum_fallsBackWhenAbsentOrUnknown() {
        Map<String, Object> withNull = new HashMap<>();
        withNull.put("mode", null);
        assertEquals(Mode.NONE, PARAM.readEnum(Map.of(), Mode.class, Mode.NONE));
        assertEquals(Mode.NONE, PARAM.readEnum(withNull, Mode.class, Mode.NONE));
        assertEquals(Mode.NONE, PARAM.readEnum(Map.of("mode", "bogus"), Mode.class, Mode.NONE));
    }
}
