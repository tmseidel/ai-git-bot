package org.remus.giteabot.util;

import tools.jackson.databind.JsonNode;

/** Null-tolerant field access on Jackson trees. */
public final class JsonNodes {

    private JsonNodes() {
    }

    /**
     * The text of {@code node.field}; {@code null} when {@code node} is {@code null} or the field is
     * missing or JSON {@code null}. Numbers and booleans come back in their text form, objects and
     * arrays as "".
     */
    public static String textOrNull(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? null : value.asString("");
    }

    /** The int value of {@code node.field}; {@code fallback} when it is missing, JSON {@code null} or not an int. */
    public static int intOr(JsonNode node, String field, int fallback) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() || !value.canConvertToInt() ? fallback : value.asInt();
    }

    /** Like {@link #textOrNull}, but stripped, and {@code null} when nothing but whitespace is left. */
    public static String strippedTextOrNull(JsonNode node, String field) {
        String text = textOrNull(node, field);
        if (text == null) {
            return null;
        }
        String stripped = text.strip();
        return stripped.isEmpty() ? null : stripped;
    }
}
