package org.remus.giteabot.audit;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PrAuditEventCanonicalJsonTest {

    /**
     * The audit hash chain covers the stored payload JSON, so its canonical form must not drift. The
     * expected string is what the Jackson 2 mapper produced before the move to Jackson 3.
     */
    @Test
    void canonicalJsonKeepsItsFormat() {
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("z", 1);
        nested.put("a", List.of("x", 2.5, true));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tool_name", "edit-file");
        payload.put("arguments", "{\"path\":\"ä.txt\"} \uD83D\uDE00\n");
        payload.put("success", true);
        payload.put("round", 3);
        payload.put("run_id", 12345678901234L);
        payload.put("nested", nested);
        payload.put("result_excerpt", null);

        assertThat(PrAuditEventService.toJson(payload)).isEqualTo(
                "{\"arguments\":\"{\\\"path\\\":\\\"ä.txt\\\"} \uD83D\uDE00\\n\","
                        + "\"nested\":{\"a\":[\"x\",2.5,true],\"z\":1},\"result_excerpt\":null,\"round\":3,"
                        + "\"run_id\":12345678901234,\"success\":true,\"tool_name\":\"edit-file\"}");
    }
}
