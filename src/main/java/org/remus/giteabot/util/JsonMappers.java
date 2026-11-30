package org.remus.giteabot.util;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Shared Jackson mappers with a non-default configuration. */
public final class JsonMappers {

    /**
     * Accepts content after the first JSON value, as Jackson 2 did ({@code {"a":1} trailing} reads
     * as {@code {"a":1}}). Jackson 3 rejects it by default. Used where the input comes from outside
     * or was persisted before the move to Jackson 3 — webhook bodies, stored MCP configurations, tool
     * arguments — so that input which parsed before still parses.
     */
    private static final ObjectMapper LENIENT = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private JsonMappers() {
    }

    public static ObjectMapper lenient() {
        return LENIENT;
    }
}
