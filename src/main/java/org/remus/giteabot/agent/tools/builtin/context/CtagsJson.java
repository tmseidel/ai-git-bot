package org.remus.giteabot.agent.tools.builtin.context;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Objects;

/** Reading ctags' {@code --output-format=json} lines (one JSON object per tag) and writing the tools' JSON output. */
final class CtagsJson {

    private static final ObjectMapper JSON = new ObjectMapper();

    private CtagsJson() {
    }

    /** The tag objects in ctags' output, one per line; lines that are not JSON objects are skipped (see {@link #parse}). */
    static List<JsonNode> tags(String ctagsOutput) {
        if (ctagsOutput == null) return List.of();
        return ctagsOutput.lines().map(CtagsJson::parse).filter(Objects::nonNull).toList();
    }

    /**
     * The tag object on {@code line}, or {@code null} when the line is not a JSON object. The
     * command output also carries ctags' stderr and may be truncated mid-line, so such lines are
     * skipped rather than failing the whole tool.
     */
    static JsonNode parse(String line) {
        try {
            JsonNode node = JSON.readTree(line);
            return node != null && node.isObject() ? node : null;
        } catch (JacksonException e) {
            return null;
        }
    }

    /** The string value of {@code fieldName}, or {@code null} when it is missing, empty or not a string. */
    static String field(JsonNode tag, String fieldName) {
        JsonNode value = tag.get(fieldName);
        if (value == null || !value.isString()) return null;
        String s = value.asString();
        return s.isEmpty() ? null : s;
    }

    /** An empty JSON object for a tool's output; {@code toString()} renders it as compact JSON. */
    static ObjectNode newObject() {
        return JSON.createObjectNode();
    }
}
